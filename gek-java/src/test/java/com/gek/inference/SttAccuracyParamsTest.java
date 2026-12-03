package com.gek.inference;

import com.gek.core.AppPaths;
import com.gek.core.AppSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SttAccuracyParamsTest {

    private static AppPaths resolvePaths(Path cwd) throws Exception {
        Method m = AppPaths.class.getDeclaredMethod("resolve", Path.class, String.class);
        m.setAccessible(true);
        return (AppPaths) m.invoke(null, cwd, null);
    }

    @Test
    void whisperServerMultipartIncludesAccuracyParams(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("proj");
        Files.createDirectories(root.resolve("gek-java"));
        Files.createDirectories(root.resolve("resources").resolve("data"));
        AppPaths paths = resolvePaths(root);
        AppSettings s = new AppSettings();
        s.whisper_beam_size = 7;
        s.whisper_no_speech_threshold = 0.55;
        s.whisper_temperature = 0.1;
        s.whisper_temperature_inc = 0.3;
        s.whisper_initial_prompt = "GEK CogniVault";
        s.whisper_carry_initial_prompt = true;
        s.whisper_suppress_non_speech_tokens = true;

        NativeRuntimeProbe.SttRuntime rt = new NativeRuntimeProbe.SttRuntime(java.util.Optional.empty(), java.util.Optional.empty(), "missing");
        WhisperServerSttEngine eng = new WhisperServerSttEngine(paths, s, rt);
        Method m = WhisperServerSttEngine.class.getDeclaredMethod("buildMultipart", Path.class, String.class, String.class);
        m.setAccessible(true);
        Path wav = tmp.resolve("a.wav");
        Files.write(wav, new byte[]{0,1,2,3});
        byte[] body = (byte[]) m.invoke(eng, wav, "----b", "en");
        String payload = new String(body, StandardCharsets.UTF_8);
        assertTrue(payload.contains("name=\"response_format\"\r\n\r\njson"));
        assertTrue(payload.contains("name=\"temperature\"\r\n\r\n0.100"));
        assertTrue(payload.contains("name=\"temperature_inc\"\r\n\r\n0.300"));
        assertTrue(payload.contains("name=\"no_speech_thold\"\r\n\r\n0.550"));
        assertTrue(payload.contains("name=\"beam_size\"\r\n\r\n7"));
        assertTrue(payload.contains("name=\"prompt\"\r\n\r\nGEK CogniVault"));
        assertTrue(payload.contains("name=\"carry_initial_prompt\"\r\n\r\ntrue"));
        assertTrue(payload.contains("name=\"suppress_non_speech\"\r\n\r\ntrue"));
        assertTrue(payload.contains("name=\"language\"\r\n\r\nen"));
    }

    @Test
    void whisperServerOmitsBeamAndPromptWhenUnset(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("proj");
        Files.createDirectories(root.resolve("gek-java"));
        Files.createDirectories(root.resolve("resources").resolve("data"));
        AppPaths paths = resolvePaths(root);
        AppSettings s = new AppSettings();
        s.whisper_beam_size = 1;
        s.whisper_initial_prompt = null;
        s.whisper_suppress_non_speech_tokens = false;
        NativeRuntimeProbe.SttRuntime rt = new NativeRuntimeProbe.SttRuntime(java.util.Optional.empty(), java.util.Optional.empty(), "missing");
        WhisperServerSttEngine eng = new WhisperServerSttEngine(paths, s, rt);
        Method m = WhisperServerSttEngine.class.getDeclaredMethod("buildMultipart", Path.class, String.class, String.class);
        m.setAccessible(true);
        Path wav = tmp.resolve("a.wav");
        Files.write(wav, new byte[]{0});
        String payload = new String((byte[]) m.invoke(eng, wav, "----b", "auto"), StandardCharsets.UTF_8);
        assertFalse(payload.contains("name=\"beam_size\""));
        assertFalse(payload.contains("name=\"prompt\""));
        assertFalse(payload.contains("name=\"suppress_non_speech\""));
        assertFalse(payload.contains("name=\"language\""));
    }

    @Test
    void nativeCliBuildsAccuracyFlags(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("proj");
        Files.createDirectories(root.resolve("gek-java"));
        Files.createDirectories(root.resolve("resources").resolve("data"));
        AppPaths paths = resolvePaths(root);
        AppSettings s = new AppSettings();
        s.whisper_beam_size = 5;
        s.whisper_no_speech_threshold = 0.6;
        s.whisper_initial_prompt = "CogniVault";
        s.whisper_carry_initial_prompt = true;
        s.whisper_suppress_non_speech_tokens = true;
        NativeSpeechToTextEngine eng = new NativeSpeechToTextEngine(paths, s);

        // Inject fake runtime so buildWhisperCppCommand can resolve binary/model
        Field rf = NativeSpeechToTextEngine.class.getDeclaredField("runtime");
        rf.setAccessible(true);
        NativeRuntimeProbe.SttRuntime fake = new NativeRuntimeProbe.SttRuntime(java.util.Optional.of("/bin/whisper-cli"), java.util.Optional.of(Path.of("/models/ggml-small.bin")), "");
        rf.set(eng, fake);

        Method bm = NativeSpeechToTextEngine.class.getDeclaredMethod("buildWhisperCppCommand", Path.class, String.class);
        bm.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> cmd = (List<String>) bm.invoke(eng, tmp.resolve("audio.wav"), "en");
        assertEquals("/bin/whisper-cli", cmd.get(0));
        assertTrue(cmd.contains("-bs"));
        assertEquals("5", cmd.get(cmd.indexOf("-bs") + 1));
        assertTrue(cmd.contains("-nth"));
        assertEquals("0.600", cmd.get(cmd.indexOf("-nth") + 1));
        assertTrue(cmd.contains("--prompt"));
        assertEquals("CogniVault", cmd.get(cmd.indexOf("--prompt") + 1));
        assertTrue(cmd.contains("--carry-initial-prompt"));
        assertTrue(cmd.contains("-sns"));
        assertTrue(cmd.contains("-l"));
        assertEquals("en", cmd.get(cmd.indexOf("-l") + 1));
    }
}
