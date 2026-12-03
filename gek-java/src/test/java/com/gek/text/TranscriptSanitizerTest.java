package com.gek.text;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TranscriptSanitizerTest {
    @Test void sanitizeRemovesArtifactsAndNormalizes() {
        assertEquals("Hello world", TranscriptSanitizer.sanitize("Hello [BLANK_AUDIO] world"));
        assertEquals("Hello world", TranscriptSanitizer.sanitize("Hello (blank audio) world"));
        assertEquals("Hello world", TranscriptSanitizer.sanitize("[music] Hello world [silence]"));
        assertEquals("", TranscriptSanitizer.sanitize("[BLANK_AUDIO]"));
        assertEquals("", TranscriptSanitizer.sanitize("  (silence)  "));
        assertEquals("", TranscriptSanitizer.sanitize(null));
    }

    @Test void isBlankOrArtifact() {
        assertTrue(TranscriptSanitizer.isBlankOrArtifact("[BLANK_AUDIO]"));
        assertTrue(TranscriptSanitizer.isBlankOrArtifact("(music)"));
        assertFalse(TranscriptSanitizer.isBlankOrArtifact("hi"));
    }

    @Test void sanitizeForOralChatRemovesAnnotationsButKeepsSpeech() {
        assertEquals("Hello world", TranscriptSanitizer.sanitizeForOralChat("Hello (case) world"));
        assertEquals("I said hello", TranscriptSanitizer.sanitizeForOralChat("I said (laughs) hello [noise]"));
        assertEquals("Hello, world", TranscriptSanitizer.sanitizeForOralChat("Hello (case) , world"));
        assertEquals("", TranscriptSanitizer.sanitizeForOralChat("(inaudible)"));
    }

    @Test void sanitizePreservesAnnotationsForPlaybackTranscription() {
        assertEquals("Hello (case) world", TranscriptSanitizer.sanitize("Hello (case) world"));
        assertEquals("I said (laughs) hello", TranscriptSanitizer.sanitize("I said (laughs) hello"));
    }
}
