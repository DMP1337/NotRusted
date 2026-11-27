package com.exteragram.messenger.player.lyrics;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LyricsRetryTest {

    @Test
    public void retryableStatuses() {
        assertTrue(LyricsRepository.isRetryableStatus(408));
        assertTrue(LyricsRepository.isRetryableStatus(429));
        assertTrue(LyricsRepository.isRetryableStatus(503));
        assertFalse(LyricsRepository.isRetryableStatus(400));
        assertFalse(LyricsRepository.isRetryableStatus(404));
    }

    @Test
    public void errorPageDetection() {
        assertTrue(LyricsRepository.looksLikeErrorPage("  <!DOCTYPE html><html>"));
        assertTrue(LyricsRepository.looksLikeErrorPage("<HTML>"));
        assertFalse(LyricsRepository.looksLikeErrorPage("{\"a\":1}"));
        assertFalse(LyricsRepository.looksLikeErrorPage("<tt xmlns=\"ttml\">"));
        assertFalse(LyricsRepository.looksLikeErrorPage(null));
    }
}
