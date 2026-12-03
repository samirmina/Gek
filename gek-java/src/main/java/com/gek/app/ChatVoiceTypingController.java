package com.gek.app;

import com.gek.audio.AutoAudioSelector;
import com.gek.audio.MicCapture;
import com.gek.core.AppPaths;
import com.gek.core.AppSettings;
import com.gek.core.PlatformSupport;
import com.gek.db.HistoryRepository;
import com.gek.db.TranslationRecord;
import com.gek.inference.SpeechToTextEngine;
import com.gek.inference.StreamingSttSession;
import com.gek.inference.StreamingTranscriptionListener;
import com.gek.inference.TranslationEngine;
import com.gek.inference.WindowedStreamingSession;
import com.gek.inject.InputAction;
import com.gek.inject.InputExecutor;
import com.gek.inject.RobotInputExecutor;
import com.gek.inject.VoiceCommandInterpreter;
import com.gek.inject.WindowsFocusManager;
import com.gek.text.SynonymReplacer;
import com.gek.text.TranscriptSanitizer;
import com.gek.text.TranslationPostProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Chat voice-typing (decoupled from live captions/HUD), chunked append-only streaming with a single
 * final sanitize/reconciliation pass. While listening, stable new text is appended to the focused
 * external field in chunks (no full-buffer delete/rewrite). On hotkey stop/finalize, the text is
 * sanitized once, composed (translation-oriented with safe fallback), and reconciled with one final
 * update, leaving text for review/edit/send (no auto-send). No GEK overlay, no HUD/live-caption coupling.
 */
public class ChatVoiceTypingController implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ChatVoiceTypingController.class);

    private final AppPaths paths;
    private final AppSettings settings;
    private final SpeechToTextEngine stt;
    private final TranslationEngine translator;
    private final InputExecutor input;
    private final VoiceCommandInterpreter commands = new VoiceCommandInterpreter();
    private final HistoryRepository history; // optional
    private final SynonymReplacer synonyms;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gek-chat-typing"); t.setDaemon(true); return t;
    });

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean finalHandled = new AtomicBoolean(false);
    private final AtomicReference<StreamingSttSession> sessionRef = new AtomicReference<>();
    private volatile MicCapture mic;
    private volatile Consumer<String> statusListener;
    private volatile Consumer<String> partialListener;

    // In-field state. Guarded by fieldLock.
    private final Object fieldLock = new Object();
    private String lastInjectedText = "";      // what is currently in the field (committed during stream)
    private String lastSeenPartial = "";       // last raw/sanitized partial seen (for stability)
    private boolean autoUpdatePaused = false;  // stop streaming appends after failed injection; final still attempts once
    private final AtomicLong partialSeq = new AtomicLong(0);

    public ChatVoiceTypingController(AppPaths paths, AppSettings settings, SpeechToTextEngine stt,
                                     TranslationEngine translator, HistoryRepository history) {
        this(paths, settings, stt, translator, history, RobotInputExecutor.forPlatform());
    }

    public ChatVoiceTypingController(AppPaths paths, AppSettings settings, SpeechToTextEngine stt,
                                     TranslationEngine translator, HistoryRepository history,
                                     InputExecutor input) {
        this.paths = paths; this.settings = settings; this.stt = stt; this.translator = translator;
        this.history = history;
        this.input = input != null ? input : RobotInputExecutor.forPlatform();
        this.synonyms = SynonymReplacer.load(paths.synonymsDir());
    }

    public void setStatusListener(Consumer<String> statusListener) { this.statusListener = statusListener; }
    /** Receives observer updates for chunked streaming/final text. */
    public void setPartialListener(Consumer<String> partialListener) { this.partialListener = partialListener; }

    private void status(String s) {
        log.info("ChatTyping: {}", s);
        if (statusListener != null) try { statusListener.accept(s); } catch (Exception ignored) {}
    }
    private void partial(String s) {
        if (partialListener != null) try { partialListener.accept(s == null ? "" : s); } catch (Exception ignored) {}
    }

    public synchronized void start() throws Exception {
        if (running.get()) { log.debug("start called but already running"); return; }
        finalHandled.set(false);
        partialSeq.set(0);
        synchronized (fieldLock) {
            lastInjectedText = "";
            lastSeenPartial = "";
            autoUpdatePaused = false;
        }
        log.info("Starting chat voice typing...");
        status("starting voice typing...");
        try { stt.warmup().exceptionally(e -> { log.warn("warmup issue: {}", e.getMessage(), e); return null; }); } catch (Exception e) { log.warn("warmup: {}", e.getMessage(), e); }

        String langHint = normalizeLang(settings.source_language);
        Path tmpDir = paths.dataDir().resolve("tmp");
        StreamingTranscriptionListener listener = new StreamingTranscriptionListener() {
            @Override public void onPartial(String text) {
                log.debug("onPartial: '{}'", text);
                handleStreamingPartial(text, langHint);
            }
            @Override public void onPartial(String text, String detectedLang) {
                String effective = effectiveLang(detectedLang, langHint);
                log.debug("onPartial with detectedLang: '{}' lang='{}'", text, effective);
                handleStreamingPartial(text, effective);
            }
            @Override public void onFinal(String text) {
                log.info("onFinal: '{}' (finalHandled={})", text, finalHandled.get());
                if (finalHandled.compareAndSet(false, true)) {
                    exec.submit(() -> finalizeText(text, langHint));
                }
            }
            @Override public void onFinal(String text, String detectedLang) {
                if (finalHandled.compareAndSet(false, true)) {
                    String effective = effectiveLang(detectedLang, langHint);
                    log.info("onFinal with detectedLang: '{}' lang='{}'", text, effective);
                    exec.submit(() -> finalizeText(text, effective));
                }
            }
            @Override public void onError(Throwable t) {
                log.error("streaming error: {}", t == null ? "unknown" : t.getMessage(), t);
                status("error: " + (t == null ? "unknown" : rootMsg(t)));
            }
        };
        StreamingSttSession session = new WindowedStreamingSession(stt, langHint, listener, tmpDir,
                WindowedStreamingSession.ACCUMULATING_MAX_WINDOW_SECONDS);
        sessionRef.set(session);

        int sr = 16000;
        float chunk = val(settings.chunk_duration, 0.25f);
        mic = new MicCapture(sr, chunk, AutoAudioSelector.resolveMicHint(settings));
        mic.setConsumer(chunkData -> {
            StreamingSttSession s = sessionRef.get();
            if (running.get() && s instanceof WindowedStreamingSession wss) {
                try { wss.accept(chunkData); } catch (Exception e) { log.debug("WindowedStreamingSession accept error: {}", e.getMessage(), e); }
            }
        });
        mic.start();
        running.set(true);
        partial("");
        status("listening (chat voice typing)");
        log.info("Chat voice typing started: langHint={}", langHint);
    }

    public synchronized void stop() {
        if (!running.getAndSet(false)) { log.debug("stop called but not running"); return; }
        log.info("Stopping chat voice typing (finalizing)...");
        status("stopping (finalizing)...");
        try { if (mic != null) { log.debug("Stopping mic"); mic.stop(); } } catch (Exception e) { log.debug("mic stop: {}", e.getMessage(), e); }
        mic = null;
        StreamingSttSession s = sessionRef.getAndSet(null);
        if (s != null) {
            try { log.debug("Stopping session"); s.stop(); } catch (Exception e) { log.debug("session stop: {}", e.getMessage(), e); }
        } else if (finalHandled.compareAndSet(false, true)) {
            status("stopped");
        }
        log.info("Chat voice typing stopped");
    }

    public boolean isRunning() { return running.get(); }

    /**
     * Chunked streaming: append only newly stable text. Never backspace/rewrite during listening,
     * preventing the delete-and-rewrite effect. Sanitization is authoritative once at finalize/stop.
     */
    private void handleStreamingPartial(String rawText, String langHint) {
        if (finalHandled.get()) { log.debug("handleStreamingPartial ignored: finalHandled"); return; }
        // Light artifact cleanup for display safety; authoritative sanitize-once happens at finalize.
        String text = TranscriptSanitizer.sanitize(rawText);
        log.debug("handleStreamingPartial: raw='{}' sanitized='{}'", rawText, text);
        if (text.isEmpty()) { log.debug("Sanitized text empty, ignoring"); return; }
        long seq = partialSeq.incrementAndGet();
        exec.submit(() -> applyStreamingPartial(text, seq));
    }

    private void applyStreamingPartial(String text, long seq) {
        if (seq != partialSeq.get() || finalHandled.get()) { log.debug("applyStreamingPartial stale: seq={} current={} finalHandled={}", seq, partialSeq.get(), finalHandled.get()); return; }
        String toAppend = null;
        synchronized (fieldLock) {
            if (autoUpdatePaused) { log.debug("applyStreamingPartial: autoUpdatePaused"); return; }
            String prevSeen = lastSeenPartial;
            lastSeenPartial = text;

            // Commit only text that is stable: common prefix between previous and current partial.
            // This avoids injecting unstable tail words that STT may revise.
            String stable = stableCommittedText(prevSeen, text);
            log.debug("applyStreamingPartial: prevSeen='{}' current='{}' stable='{}' lastInjected='{}'", prevSeen, text, stable, lastInjectedText);
            if (stable.length() < lastInjectedText.length()) {
                // STT revised earlier text; do not rewrite during stream. Wait for finalize.
                log.debug("STT revised earlier text, skipping injection");
                partial(lastInjectedText);
                return;
            }
            if (stable.startsWith(lastInjectedText) && stable.length() > lastInjectedText.length()) {
                toAppend = stable.substring(lastInjectedText.length());
            }
            if (toAppend == null || toAppend.isEmpty()) {
                log.debug("Nothing to append");
                partial(lastInjectedText);
                return;
            }
        }

        // Append outside lock? No: keep injection serialized and state consistent.
        synchronized (fieldLock) {
            if (seq != partialSeq.get() || finalHandled.get() || autoUpdatePaused) { log.debug("applyStreamingPartial stale after lock recheck"); return; }
            String stable = stableCommittedText(lastSeenPartial, text);
            // re-evaluate against current injected state
            String currentStable = stableCommittedText(lastSeenPartial, text);
            if (!currentStable.startsWith(lastInjectedText) || currentStable.length() <= lastInjectedText.length()) {
                log.debug("Current stable no longer matches injected state");
                partial(lastInjectedText);
                return;
            }
            String append = currentStable.substring(lastInjectedText.length());
            log.debug("Injecting append: '{}'", append);
            boolean ok = input.executeAll(List.of(InputAction.typeText(append)), false);
            if (ok) {
                lastInjectedText = lastInjectedText + append;
                partial(lastInjectedText);
                status("listening (typing...)");
                log.debug("Injection OK, lastInjectedText now: '{}'", lastInjectedText);
            } else {
                autoUpdatePaused = true;
                status("target not secured (auto-update paused)");
                log.warn("Injection failed, autoUpdatePaused=true");
            }
        }
    }

    /**
     * Stable committed text = common prefix of previous and current partial, but never shorter than
     * already injected text. Only this stable prefix may be appended during streaming.
     */
    static String stableCommittedText(String previousPartial, String currentPartial) {
        String prev = previousPartial == null ? "" : previousPartial;
        String cur = currentPartial == null ? "" : currentPartial;
        int cp = commonPrefixLength(prev, cur);
        // Commit common prefix; if identical, whole text is stable.
        return cur.substring(0, cp);
    }

    /** Translate text for chat field when translation-oriented; falls back to transcript on failure/unusable output. */
    private String translateForChat(String prepared, String srcLang, String tgtLang) {
        if (tgtLang.equalsIgnoreCase(srcLang)) return prepared;
        if ("auto".equalsIgnoreCase(srcLang)) {
            // cannot translate reliably from unknown source; keep transcript
            return prepared;
        }
        try {
            String translated = translator.translate(prepared, srcLang, tgtLang).join();
            if (translated == null || translated.isBlank() || TranslationPostProcessor.isRepetitive(translated, prepared)) {
                return prepared;
            }
            return translated;
        } catch (Exception e) {
            log.debug("translation fallback: {}", e.getMessage());
            return prepared;
        }
    }

    /**
     * Reconcile field with {@code newText} using append-only injection. Never deletes/backspaces
     * already-injected text, preserving user trust and avoiding destructive rewrites. If the final
     * text extends what was injected, only the missing suffix is appended. If the final text diverges
     * from injected text, no deletion is performed; we keep the injected content and log the divergence.
     */
    private boolean replaceInjectedText(String newText, boolean allowWhenPaused) {
        String next = newText == null ? "" : newText;
        synchronized (fieldLock) {
            if (next.equals(lastInjectedText)) { log.debug("replaceInjectedText: no change needed"); return true; }
            if (autoUpdatePaused && !allowWhenPaused) { log.debug("replaceInjectedText: paused and not allowed"); return false; }
            String prev = lastInjectedText;

            if (next.startsWith(prev)) {
                String suffix = next.substring(prev.length());
                if (suffix.isEmpty()) { return true; }
                log.debug("replaceInjectedText: append-only suffix='{}' prevLen={} nextLen={}", suffix, prev.length(), next.length());
                boolean ok = input.executeAll(List.of(InputAction.typeText(suffix)), false);
                if (ok) {
                    lastInjectedText = next;
                    autoUpdatePaused = false;
                    log.info("replaceInjectedText: OK (append), lastInjected='{}'", lastInjectedText);
                    return true;
                }
                if (!allowWhenPaused) autoUpdatePaused = true;
                status("not-injected (target not secured)");
                log.warn("replaceInjectedText: append injection failed, autoUpdatePaused={}", autoUpdatePaused);
                return false;
            }

            int prefix = commonPrefixLength(prev, next);
            log.warn("replaceInjectedText: no-delete policy kept injected text; divergence at prefix={} prevLen={} nextLen={} prev='{}' next='{}'",
                    prefix, prev.length(), next.length(), prev, next);
            partial(prev);
            return true;
        }
    }

    static int commonPrefixLength(String a, String b) {
        if (a == null || b == null) return 0;
        int max = Math.min(a.length(), b.length());
        int i = 0;
        while (i < max && a.charAt(i) == b.charAt(i)) i++;
        return i;
    }

    /** Finalize recognized text: sanitize once, compose, single final reconciliation, leave for review. */
    private void finalizeText(String rawText, String langHint) {
        try {
            log.info("finalizeText: raw='{}' langHint={}", rawText, langHint);
            partialSeq.incrementAndGet(); // invalidate in-flight streaming appends
            // Authoritative sanitization happens once here (end of chat typing session / stop).
            String text = TranscriptSanitizer.sanitize(rawText);
            log.debug("After sanitization: '{}'", text);
            if (text.isEmpty()) {
                status("stopped (no speech)");
                partial(lastInjectedTextSafe());
                return;
            }
            String srcLang = nvl(langHint, "auto");
            String prepared = synonyms.apply(text, srcLang);
            log.debug("After synonyms: '{}'", prepared);

            VoiceCommandInterpreter.Interpretation interp = commands.interpret(prepared);
            log.debug("Command interpretation: isCommand={} description='{}' actions={}", interp.command(), interp.description(), interp.actions());
            if (interp.command()) {
                // Commands execute as a single final action; replace any streamed text? keep as-is and execute command.
                boolean ok = input.executeAll(interp.actions(), false);
                status((ok ? "command: " : "command-failed: ") + interp.description());
                log.info("Command executed: ok={} description='{}'", ok, interp.description());
                if (history != null) {
                    try { history.save(TranslationRecord.ofNew(prepared, srcLang, "[" + interp.description() + "]", srcLang, "dictation-cmd", null, "mic")); } catch (Exception e) { log.debug("history save: {}", e.getMessage(), e); }
                }
                partial(lastInjectedTextSafe());
                return;
            }

            String tgtLang = nvl(settings.target_language, "en");
            String outText;
            String translationNote = null;
            boolean translatedApplied = false;

            if (tgtLang.equalsIgnoreCase(srcLang)) {
                outText = prepared;
                log.debug("Same source/target lang, using prepared");
            } else {
                try {
                    String translated = translator.translate(prepared, srcLang, tgtLang).join();
                    log.debug("Translation result: '{}'", translated);
                    if (translated == null || translated.isBlank() || TranslationPostProcessor.isRepetitive(translated, prepared)) {
                        translationNote = "translation unavailable/invalid (inserted transcript)";
                        outText = prepared;
                        tgtLang = srcLang;
                        log.debug("Translation rejected (repetitive/blank)");
                    } else {
                        outText = translated;
                        translatedApplied = true;
                        log.debug("Translation accepted");
                    }
                } catch (Exception e) {
                    translationNote = "translation failed (inserted transcript): " + e.getMessage();
                    outText = prepared;
                    tgtLang = srcLang;
                    log.warn("Translation failed: {}", e.getMessage(), e);
                }
            }

            // Single final reconciliation (sanitize-once result). Append-only: never delete/rewrite injected text.
            String beforeInject = lastInjectedTextSafe();
            log.debug("Final reconciliation: outText='{}' lastInjected='{}'", outText, beforeInject);
            boolean ok = replaceInjectedText(outText, true);
            String actual = lastInjectedTextSafe();
            String baseStatus;
            if (ok && actual.equals(outText)) {
                baseStatus = "ready: " + preview(outText);
            } else if (ok && !actual.equals(outText)) {
                baseStatus = "kept (no-delete): " + preview(actual) + " | final: " + preview(outText);
            } else {
                baseStatus = "not-injected (target not secured): " + preview(outText);
            }
            status(translationNote == null ? baseStatus : translationNote + " — " + baseStatus);
            partial(actual);
            log.info("Finalize complete: ok={} actual='{}' final='{}' translated={}", ok, actual, outText, translatedApplied);
            if (history != null) {
                try {
                    history.save(TranslationRecord.ofNew(prepared, srcLang, translatedApplied ? outText : prepared, translatedApplied ? tgtLang : srcLang, "dictation", null, "mic"));
                } catch (Exception e) { log.debug("history save: {}", e.getMessage(), e); }
            }
        } catch (Exception e) {
            log.error("finalize failed: {}", e.getMessage(), e);
            status("error: " + e.getMessage());
        }
    }

    private String lastInjectedTextSafe() {
        synchronized (fieldLock) { return lastInjectedText; }
    }

    /** Test hook: run finalize logic directly (no mic/session). */
    void finalizeForTest(String rawText, String langHint) {
        finalHandled.set(true);
        finalizeText(rawText, normalizeLang(langHint));
    }

    /** Test hook: simulate a streaming partial (chunked append-only). */
    void partialForTest(String rawText, String langHint) {
        String effective = normalizeLang(langHint);
        String text = TranscriptSanitizer.sanitize(rawText);
        if (text.isEmpty()) return;
        long seq = partialSeq.incrementAndGet();
        applyStreamingPartial(text, seq);
    }

    private static String effectiveLang(String detectedLang, String fallback) {
        return (detectedLang != null && !detectedLang.isBlank()) ? detectedLang : fallback;
    }

    private static String normalizeLang(String s) {
        if (s == null) return null; String v = s.trim();
        if (v.isEmpty() || v.equalsIgnoreCase("auto") || v.equalsIgnoreCase("detected")) return null;
        return v;
    }
    private static String nvl(String v, String d) { return (v == null || v.isBlank()) ? d : v; }
    private static float val(Double v, float d) { return v == null ? d : v.floatValue(); }
    private static float val(Float v, float d) { return v == null ? d : v; }
    private static String preview(String s) { return s.length() <= 60 ? s : s.substring(0, 57) + "..."; }
    private static String rootMsg(Throwable t) {
        Throwable c = t; while (c != null && c.getCause() != null) c = c.getCause();
        if (c == null) return "error";
        return c.getMessage() == null ? c.toString() : c.getMessage();
    }

    @Override public void close() { stop(); exec.shutdownNow(); }
}
