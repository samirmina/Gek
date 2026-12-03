package com.gek.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SettingsStoreTest {
    @TempDir Path tmp;

    @Test void loadMissingReturnsNormalizedDefaults() {
        Path p = tmp.resolve("nope.json");
        AppSettings s = new SettingsStore(p).load();
        assertNotNull(s);
        assertEquals("native", s.inference_mode);
        assertEquals("auto", s.source_language);
        assertEquals("en", s.target_language);
        assertEquals("", s.sidecar_python);
    }

    @Test void loadInvalidReturnsNormalizedDefaults() throws Exception {
        Path p = tmp.resolve("bad.json");
        Files.writeString(p, "{ not valid json");
        AppSettings s = new SettingsStore(p).load();
        assertNotNull(s);
        assertEquals("native", s.inference_mode);
        assertEquals("auto", s.source_language);
        assertEquals("en", s.target_language);
    }

    @Test void saveAndLoadRoundTrip() throws Exception {
        Path p = tmp.resolve("nested/dir/settings.json");
        SettingsStore store = new SettingsStore(p);
        AppSettings s = AppSettings.defaults();
        s.preset = "Fast";
        s.target_language = "ar";
        s.whisper_model = "medium";
        s.whisper_beam_size = 3;
        s.whisper_initial_prompt = "GEK terms";
        s.whisper_carry_initial_prompt = true;
        s.whisper_suppress_non_speech_tokens = true;
        s.whisper_temperature = 0.1;
        s.whisper_temperature_inc = 0.3;
        s.putExtra("custom_flag", true);
        store.save(s);
        assertTrue(Files.exists(p));

        AppSettings loaded = store.load();
        assertEquals("Fast", loaded.preset);
        assertEquals("ar", loaded.target_language);
        assertEquals("medium", loaded.whisper_model);
        assertEquals(3, loaded.whisper_beam_size);
        assertEquals("GEK terms", loaded.whisper_initial_prompt);
        assertTrue(loaded.whisper_carry_initial_prompt);
        assertTrue(loaded.whisper_suppress_non_speech_tokens);
        assertEquals(0.1, loaded.whisper_temperature, 0.0001);
        assertEquals(0.3, loaded.whisper_temperature_inc, 0.0001);
        assertEquals(true, loaded.extra.get("custom_flag"));
        assertEquals("native", loaded.inference_mode);
    }

    @Test void normalizesSttAccuracyBounds() throws Exception {
        Path p = tmp.resolve("stt.json");
        Files.writeString(p, "{\"whisper_beam_size\":0,\"whisper_temperature\":9,\"whisper_temperature_inc\":-1,\"whisper_no_speech_threshold\":2,\"whisper_initial_prompt\":\"  \"}");
        AppSettings r = new SettingsStore(p).load();
        assertEquals(5, r.whisper_beam_size);
        assertEquals(1.0, r.whisper_temperature, 0.0001);
        assertEquals(0.0, r.whisper_temperature_inc, 0.0001);
        assertEquals(1.0, r.whisper_no_speech_threshold, 0.0001);
        assertNull(r.whisper_initial_prompt);
        assertFalse(r.whisper_carry_initial_prompt);
        assertFalse(r.whisper_suppress_non_speech_tokens);
    }

    @Test void loadNormalizesBlankAndAutoInferenceMode() throws Exception {
        Path p = tmp.resolve("s.json");
        Files.writeString(p, "{\"inference_mode\":\"  \",\"source_language\":\"\",\"target_language\":\"\",\"sidecar_python\":null}");
        AppSettings s = new SettingsStore(p).load();
        assertEquals("native", s.inference_mode);
        assertEquals("auto", s.source_language);
        assertEquals("en", s.target_language);
        assertEquals("", s.sidecar_python);

        Files.writeString(p, "{\"inference_mode\":\"auto\"}");
        assertEquals("native", new SettingsStore(p).load().inference_mode);

        Files.writeString(p, "{\"inference_mode\":\" SIDECAR \"}");
        assertEquals("sidecar", new SettingsStore(p).load().inference_mode);
    }

    @Test void loadEmptyJsonYieldsDefaults() throws Exception {
        Path p = tmp.resolve("nullish.json");
        Files.writeString(p, "null");
        AppSettings s = new SettingsStore(p).load();
        assertEquals("native", s.inference_mode);
        assertEquals("auto", s.source_language);
        assertEquals("en", s.target_language);
    }
}
