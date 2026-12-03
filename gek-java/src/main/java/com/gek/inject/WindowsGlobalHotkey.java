package com.gek.inject;

import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Registers a global hotkey on Windows and invokes callback on WM_HOTKEY.
 * Must run a message loop on its own thread. Validate on Windows.
 */
public class WindowsGlobalHotkey implements GlobalHotkey {
    private static final Logger log = LoggerFactory.getLogger(WindowsGlobalHotkey.class);
    public static final int MOD_ALT = 0x0001;
    public static final int MOD_CONTROL = 0x0002;
    public static final int MOD_SHIFT = 0x0004;
    public static final int MOD_WIN = 0x0008;
    /** Prevents repeated WM_HOTKEY while keys are held; supported on modern Windows. */
    public static final int MOD_NOREPEAT = 0x4000;
    private static final long CALLBACK_DEBOUNCE_MS = 350;

    private final int id;
    private final int modifiers;
    private final int vk;
    private final Runnable onHotkey;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger threadId = new AtomicInteger(0);
    private volatile long lastCallbackAtMs = 0L;
    private Thread thread;

    public WindowsGlobalHotkey(int id, int modifiers, int vk, Runnable onHotkey) {
        this.id = id; this.modifiers = modifiers; this.vk = vk; this.onHotkey = onHotkey;
    }

    @Override public boolean isSupported() { return System.getProperty("os.name","").toLowerCase().contains("win"); }

    @Override public void start() {
        if (running.get()) return;
        running.set(true);
        thread = new Thread(this::loop, "gek-hotkey");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        threadId.set(Kernel32.INSTANCE.GetCurrentThreadId());
        User32 u = User32.INSTANCE;
        int regModifiers = withNoRepeat(modifiers);
        boolean ok = u.RegisterHotKey(null, id, regModifiers, vk);
        int err = ok ? 0 : Kernel32.INSTANCE.GetLastError();
        if (!ok && regModifiers != modifiers) {
            log.warn("RegisterHotKey with MOD_NOREPEAT failed id={} mod={} vk={} err={}, retrying without MOD_NOREPEAT", id, regModifiers, vk, err);
            regModifiers = modifiers;
            ok = u.RegisterHotKey(null, id, regModifiers, vk);
            err = ok ? 0 : Kernel32.INSTANCE.GetLastError();
        }
        log.info("RegisterHotKey id={} mod={} vk={} ok={} err={} threadId={}", id, regModifiers, vk, ok, err, threadId.get());
        if (!ok) { running.set(false); threadId.set(0); return; }
        WinUser.MSG msg = new WinUser.MSG();
        try {
            while (running.get()) {
                int r = u.GetMessage(msg, null, 0, 0);
                if (r == 0 || r == -1) { log.debug("GetMessage returned {}, exiting loop", r); break; }
                if (msg.message == WinUser.WM_HOTKEY && msg.wParam.intValue() == id) {
                    long now = System.currentTimeMillis();
                    long since = now - lastCallbackAtMs;
                    if (since < CALLBACK_DEBOUNCE_MS) {
                        log.debug("WM_HOTKEY debounced id={} sinceMs={} threadId={}", id, since, Thread.currentThread().getId());
                    } else {
                        lastCallbackAtMs = now;
                        log.debug("WM_HOTKEY received id={} threadId={}", id, Thread.currentThread().getId());
                        dispatchCallbackAsync();
                    }
                }
                u.TranslateMessage(msg);
                u.DispatchMessage(msg);
            }
        } catch (Exception e) {
            log.error("Hotkey message loop exception: {}", e.getMessage(), e);
        } finally {
            try { u.UnregisterHotKey(null, id); } catch (Throwable t) { log.debug("UnregisterHotKey failed: {}", t.getMessage()); }
            threadId.set(0);
            log.info("Hotkey unregistered id={}", id);
        }
    }

    private void dispatchCallbackAsync() {
        final Runnable cb = onHotkey;
        if (cb == null) return;
        Thread t = new Thread(() -> {
            try { cb.run(); }
            catch (Exception e) { log.error("hotkey callback error: {}", e.getMessage(), e); }
        }, "gek-hotkey-callback-" + id + "-" + System.currentTimeMillis());
        t.setDaemon(true);
        t.start();
    }

    static int withNoRepeat(int modifiers) {
        return (modifiers & MOD_NOREPEAT) != 0 ? modifiers : (modifiers | MOD_NOREPEAT);
    }

    @Override public void stop() {
        if (!running.getAndSet(false)) return;
        int tid = threadId.get();
        if (tid != 0) {
            try { User32.INSTANCE.PostThreadMessage(tid, WinUser.WM_QUIT, new com.sun.jna.platform.win32.WinDef.WPARAM(0), new com.sun.jna.platform.win32.WinDef.LPARAM(0)); }
            catch (Throwable t) { log.debug("PostThreadMessage failed: {}", t.getMessage()); }
        }
    }
    @Override public void close() { stop(); }

    /** Parse combos like CTRL+SHIFT+SPACE. Unknown keys are preserved as invalid for explicit handling. */
    public static HotkeySpec parse(String spec) {
        String raw = spec == null ? "" : spec.trim();
        if (raw.isEmpty()) raw = "CTRL+SHIFT+SPACE";
        int mod = 0;
        Integer vk = null;
        Set<String> unknown = new LinkedHashSet<>();
        for (String p : raw.split("\\+")) {
            String t = p.trim().toUpperCase(Locale.ROOT);
            if (t.isEmpty()) continue;
            switch (t) {
                case "CTRL", "CONTROL" -> mod |= MOD_CONTROL;
                case "SHIFT" -> mod |= MOD_SHIFT;
                case "ALT" -> mod |= MOD_ALT;
                case "WIN", "WINDOWS", "META", "SUPER" -> mod |= MOD_WIN;
                case "SPACE", "SPACEBAR" -> vk = KeyEvent.VK_SPACE;
                case "ENTER", "RETURN" -> vk = KeyEvent.VK_ENTER;
                case "ESC", "ESCAPE" -> vk = KeyEvent.VK_ESCAPE;
                case "TAB" -> vk = KeyEvent.VK_TAB;
                case "BACKSPACE" -> vk = KeyEvent.VK_BACK_SPACE;
                case "DELETE", "DEL" -> vk = KeyEvent.VK_DELETE;
                case "UP" -> vk = KeyEvent.VK_UP;
                case "DOWN" -> vk = KeyEvent.VK_DOWN;
                case "LEFT" -> vk = KeyEvent.VK_LEFT;
                case "RIGHT" -> vk = KeyEvent.VK_RIGHT;
                default -> {
                    Integer parsed = parseKeyToken(t);
                    if (parsed != null) vk = parsed;
                    else unknown.add(t);
                }
            }
        }
        if (vk == null) vk = KeyEvent.VK_SPACE;
        String canonical = canonical(mod, vk);
        boolean valid = unknown.isEmpty() && vk > 0;
        return new HotkeySpec(mod, vk, canonical, valid, List.copyOf(new ArrayList<>(unknown)));
    }

    private static Integer parseKeyToken(String t) {
        if (t == null || t.isBlank()) return null;
        if (t.length() == 1) {
            char c = t.charAt(0);
            if (c >= 'A' && c <= 'Z') return KeyEvent.getExtendedKeyCodeForChar(c);
            if (c >= '0' && c <= '9') return KeyEvent.getExtendedKeyCodeForChar(c);
        }
        if (t.matches("F([1-9]|1[0-9]|2[0-4])")) {
            try { return (int) KeyEvent.class.getField("VK_" + t).get(null); } catch (Exception ignored) {}
        }
        try { return (int) KeyEvent.class.getField("VK_" + t).get(null); } catch (Exception ignored) {}
        return null;
    }

    static String canonical(int modifiers, int vk) {
        List<String> parts = new ArrayList<>(4);
        if ((modifiers & MOD_CONTROL) != 0) parts.add("CTRL");
        if ((modifiers & MOD_SHIFT) != 0) parts.add("SHIFT");
        if ((modifiers & MOD_ALT) != 0) parts.add("ALT");
        if ((modifiers & MOD_WIN) != 0) parts.add("WIN");
        parts.add(keyName(vk));
        return String.join("+", parts);
    }

    private static String keyName(int vk) {
        return switch (vk) {
            case KeyEvent.VK_SPACE -> "SPACE";
            case KeyEvent.VK_ENTER -> "ENTER";
            case KeyEvent.VK_ESCAPE -> "ESC";
            case KeyEvent.VK_TAB -> "TAB";
            case KeyEvent.VK_BACK_SPACE -> "BACKSPACE";
            case KeyEvent.VK_DELETE -> "DELETE";
            case KeyEvent.VK_UP -> "UP";
            case KeyEvent.VK_DOWN -> "DOWN";
            case KeyEvent.VK_LEFT -> "LEFT";
            case KeyEvent.VK_RIGHT -> "RIGHT";
            default -> {
                if (vk >= KeyEvent.VK_F1 && vk <= KeyEvent.VK_F24) yield "F" + (vk - KeyEvent.VK_F1 + 1);
                if (vk >= KeyEvent.VK_A && vk <= KeyEvent.VK_Z) yield String.valueOf((char) ('A' + (vk - KeyEvent.VK_A)));
                if (vk >= KeyEvent.VK_0 && vk <= KeyEvent.VK_9) yield String.valueOf((char) ('0' + (vk - KeyEvent.VK_0)));
                String txt = KeyEvent.getKeyText(vk);
                if (txt == null || txt.isBlank() || txt.startsWith("Unknown")) yield "VK_" + vk;
                yield txt.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
            }
        };
    }

    public record HotkeySpec(int modifiers, int vk, String canonical, boolean valid, List<String> unknownTokens) {
        public HotkeySpec(int modifiers, int vk) {
            this(modifiers, vk, WindowsGlobalHotkey.canonical(modifiers, vk), true, List.of());
        }
    }
}
