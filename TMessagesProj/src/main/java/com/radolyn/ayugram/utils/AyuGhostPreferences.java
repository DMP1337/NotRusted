package com.radolyn.ayugram.utils;

import com.radolyn.ayugram.AyuConfig;

import java.util.concurrent.ConcurrentHashMap;

public class AyuGhostPreferences {
    public static final String ghostReadExclusionPrefix = "ghostModeReadExclusion_";
    public static final String ghostTypingExclusionPrefix = "ghostModeTypingExclusion_";
    private static final ConcurrentHashMap<Long, Boolean> ghostModeReadExclusions = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Boolean> ghostModeTypingExclusions = new ConcurrentHashMap<>();

    public static void setGhostModeReadExclusion(long chatId, boolean value) {
        long key = Math.abs(chatId);
        ghostModeReadExclusions.put(key, value);
        AyuConfig.setGhostReadExcluded(key, value);
    }

    public static boolean getGhostModeReadExclusion(long chatId) {
        long key = Math.abs(chatId);
        return ghostModeReadExclusions.computeIfAbsent(key, k -> {
            if (AyuConfig.isGhostReadExcluded(k)) {
                return true;
            }
            return AyuConfig.getPreferences().getBoolean(ghostReadExclusionPrefix + k, false);
        });
    }

    public static void setGhostModeTypingExclusion(long chatId, boolean value) {
        long key = Math.abs(chatId);
        ghostModeTypingExclusions.put(key, value);
        AyuConfig.setGhostTypingExcluded(key, value);
    }

    public static boolean getGhostModeTypingExclusion(long chatId) {
        long key = Math.abs(chatId);
        return ghostModeTypingExclusions.computeIfAbsent(key, k -> {
            if (AyuConfig.isGhostTypingExcluded(k)) {
                return true;
            }
            return AyuConfig.getPreferences().getBoolean(ghostTypingExclusionPrefix + k, false);
        });
    }

    public static void clearCache() {
        ghostModeReadExclusions.clear();
        ghostModeTypingExclusions.clear();
    }
}
