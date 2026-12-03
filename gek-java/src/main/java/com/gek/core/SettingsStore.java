package com.gek.core;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class SettingsStore {
    private static final Logger log = LoggerFactory.getLogger(SettingsStore.class);
    private final Path path;
    private final ObjectMapper mapper;

    public SettingsStore(Path path) {
        this.path = path;
        this.mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    public AppSettings load() {
        if (!Files.exists(path)) {
            log.info("Settings not found at {}, using defaults", path);
            return normalize(AppSettings.defaults());
        }
        try {
            AppSettings s = mapper.readValue(path.toFile(), AppSettings.class);
            if (s == null) s = AppSettings.defaults();
            return normalize(s);
        } catch (Exception e) {
            log.warn("Failed to load settings {}, using defaults: {}", path, e.getMessage());
            return normalize(AppSettings.defaults());
        }
    }

    private static AppSettings normalize(AppSettings s) {
        if (s == null) s = AppSettings.defaults();
        if (s.inference_mode == null || s.inference_mode.isBlank() || "auto".equalsIgnoreCase(s.inference_mode.trim())) {
            s.inference_mode = "native";
        } else {
            s.inference_mode = s.inference_mode.trim().toLowerCase();
        }
        if (s.sidecar_python == null) s.sidecar_python = "";
        if (s.source_language == null || s.source_language.isBlank()) s.source_language = "auto";
        if (s.target_language == null || s.target_language.isBlank()) s.target_language = "en";
        if (s.whisper_beam_size == null || s.whisper_beam_size < 1) s.whisper_beam_size = 5;
        if (s.whisper_beam_size > 10) s.whisper_beam_size = 10;
        if (s.whisper_no_speech_threshold == null) s.whisper_no_speech_threshold = 0.6;
        if (s.whisper_log_prob_threshold == null) s.whisper_log_prob_threshold = -1.0;
        if (s.whisper_compression_ratio_threshold == null) s.whisper_compression_ratio_threshold = 2.4;
        if (s.whisper_temperature == null) s.whisper_temperature = 0.0;
        if (s.whisper_temperature_inc == null) s.whisper_temperature_inc = 0.2;
        s.whisper_temperature = Math.max(0.0, Math.min(1.0, s.whisper_temperature));
        s.whisper_temperature_inc = Math.max(0.0, Math.min(1.0, s.whisper_temperature_inc));
        s.whisper_no_speech_threshold = Math.max(0.0, Math.min(1.0, s.whisper_no_speech_threshold));
        if (s.whisper_initial_prompt != null) {
            String p = s.whisper_initial_prompt.trim();
            s.whisper_initial_prompt = p.isEmpty() ? null : p;
        }
        if (s.whisper_carry_initial_prompt == null) s.whisper_carry_initial_prompt = Boolean.FALSE;
        if (s.whisper_suppress_non_speech_tokens == null) s.whisper_suppress_non_speech_tokens = Boolean.FALSE;
        return s;
    }

    public void save(AppSettings settings) {
        try {
            Files.createDirectories(path.getParent());
            mapper.writeValue(path.toFile(), settings);
        } catch (IOException e) {
            log.error("Failed to save settings {}: {}", path, e.getMessage(), e);
        }
    }
}
