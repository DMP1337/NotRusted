package com.exteragram.messenger.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.extractor.SeekMap;

import org.junit.Test;

public class PlayerParityTest {

    @Test
    public void estimateSeekMapIsSeekableAndClamped() {
        SeekableFragmentsExtractorsFactory.EstimateSeekMap map =
                new SeekableFragmentsExtractorsFactory.EstimateSeekMap(10_000_000L, 1000L, 101_000L);
        assertTrue(map.isSeekable());
        assertEquals(10_000_000L, map.getDurationUs());
        SeekMap.SeekPoints start = map.getSeekPoints(0);
        assertEquals(1000L, start.first.position);
        SeekMap.SeekPoints mid = map.getSeekPoints(5_000_000L);
        assertTrue(mid.first.position > 1000L && mid.first.position <= 100_999L);
        SeekMap.SeekPoints beyond = map.getSeekPoints(99_000_000L);
        assertTrue(beyond.first.position <= 100_999L);
    }
}
