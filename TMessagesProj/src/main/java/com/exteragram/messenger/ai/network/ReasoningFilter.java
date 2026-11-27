package com.exteragram.messenger.ai.network;

import com.exteragram.messenger.nativecore.NotRustedNative;

import java.util.Locale;

public final class ReasoningFilter {

    private static final String OPEN = "<think>";
    private static final String CLOSE = "</think>";

    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private boolean inReasoning;
    private boolean reasoningSignal;

    public static String strip(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String nativeOut = NotRustedNative.stripReasoning(text);
        if (nativeOut != null) {
            return nativeOut;
        }
        ReasoningFilter filter = new ReasoningFilter();
        String out = filter.filter(text);
        return out + filter.flush();
    }

    public String consumeReasoning() {
        if (reasoning.length() == 0) {
            return null;
        }
        String text = reasoning.toString();
        reasoning.setLength(0);
        return text;
    }

    public boolean consumeReasoningSignal() {
        boolean signal = reasoningSignal;
        reasoningSignal = false;
        return signal;
    }

    public String filter(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return "";
        }
        pending.append(chunk);
        StringBuilder out = new StringBuilder();
        while (pending.length() > 0) {
            if (inReasoning) {
                reasoningSignal = true;
                int close = indexOfIgnoreCase(CLOSE);
                if (close < 0) {
                    int keep = tailLength(CLOSE);
                    reasoning.append(pending, 0, pending.length() - keep);
                    pending.delete(0, pending.length() - keep);
                    break;
                }
                reasoning.append(pending, 0, close);
                pending.delete(0, close + CLOSE.length());
                inReasoning = false;
                continue;
            }
            int open = indexOfIgnoreCase(OPEN);
            if (open < 0) {
                int keep = tailLength(OPEN);
                out.append(pending, 0, pending.length() - keep);
                pending.delete(0, pending.length() - keep);
                break;
            }
            out.append(pending, 0, open);
            pending.delete(0, open + OPEN.length());
            inReasoning = true;
            reasoningSignal = true;
        }
        return out.toString();
    }

    public String flush() {
        String rest = inReasoning ? "" : pending.toString();
        pending.setLength(0);
        inReasoning = false;
        return rest;
    }

    private int indexOfIgnoreCase(String tag) {
        final String text = pending.toString();
        int max = text.length() - tag.length();
        for (int i = 0; i <= max; i++) {
            if (tag.regionMatches(true, 0, text, i, tag.length())) {
                return i;
            }
        }
        return -1;
    }

    private int tailLength(String tag) {
        int max = Math.min(tag.length() - 1, pending.length());
        for (int size = max; size > 0; size--) {
            String tail = pending.substring(pending.length() - size).toLowerCase(Locale.ROOT);
            if (tail.length() == size && tag.startsWith(tail)) {
                return size;
            }
        }
        return 0;
    }
}
