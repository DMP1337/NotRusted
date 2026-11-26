/*
 * This is the source code of AyuGram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright @Radolyn, 2023
 */

package com.radolyn.ayugram.utils;

import com.radolyn.ayugram.AyuConfig;

import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;

public class AyuState {
    private static final AyuStateVariable allowReadPacket = new AyuStateVariable();
    private static final AyuStateVariable hideSelection = new AyuStateVariable();
    private static final ConcurrentHashMap<Long, ArrayList<Integer>> deletePermitted = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, ArrayList<Integer>> deleteKept = new ConcurrentHashMap<>();

    public static void setAllowReadPacket(boolean val, int resetAfter) {
        allowReadPacket.set(val, resetAfter);
    }

    public static boolean getAllowReadPacket() {
        return AyuConfig.getSendReadMessagePackets() || allowReadPacket.process();
    }

    public static boolean peekAllowReadPacket() {
        return AyuConfig.getSendReadMessagePackets() || allowReadPacket.peek();
    }

    public static void setHideSelection(boolean val, int resetAfter) {
        hideSelection.set(val, resetAfter);
    }

    public static boolean getHideSelection() {
        return hideSelection.process();
    }

    public static synchronized void permitDeleteMessage(long dialogId, int messageId) {
        var list = deletePermitted.computeIfAbsent(dialogId, k -> new ArrayList<>());
        list.add(messageId);
    }

    public static synchronized boolean isDeletePermitted(long dialogId, int messageId) {
        var list = deletePermitted.get(dialogId);
        return list != null && list.contains(messageId);
    }

    public static synchronized void keepDeletedMessages(long dialogId, ArrayList<Integer> messageIds) {
        var list = deleteKept.computeIfAbsent(dialogId, k -> new ArrayList<>());
        list.addAll(messageIds);
    }

    public static synchronized boolean isDeleteKept(long dialogId, int messageId) {
        var list = deleteKept.get(dialogId);
        return list != null && list.contains(messageId);
    }

    public static void releaseKeptMessages(long dialogId) {
        deleteKept.remove(dialogId);
    }

    public static synchronized void messageDeleted(long dialogId, int messageId) {
        var list = deletePermitted.get(dialogId);
        if (list == null) {
            return;
        }
        list.remove((Object) messageId);
    }

    public static synchronized void resetForTests() {
        setAllowReadPacket(false, 0);
        setHideSelection(false, 0);
        deletePermitted.clear();
        deleteKept.clear();
    }
}
