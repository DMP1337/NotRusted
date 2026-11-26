package com.radolyn.ayugram.utils;

import com.radolyn.ayugram.AyuConfig;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stories;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public class AyuGhostUtils {

    private static final int OFFLINE_DELAY_MS = 1000;

    public static volatile boolean storyGhostSession;

    private static final Set<TLObject> bypassed = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    public enum GhostRequestKind {
        TYPING,
        READ_MESSAGE,
        GET_MESSAGES_VIEWS,
        READ_STORIES,
        UPDATE_STATUS,
        MESSAGE_SEND,
        ONLINE_ACTIVITY,
        OTHER
    }

    public enum GhostPolicyAction {
        ALLOW,
        BLOCK,
        BLOCK_WITH_FAKE_READ,
        STRIP_VIEWS_INCREMENT,
        FORCE_OFFLINE_STATUS
    }

    public record GhostPolicyDecision(
            GhostRequestKind kind,
            GhostPolicyAction action,
            Long dialogId,
            boolean bypassed,
            boolean scheduleReadAfterSend,
            boolean scheduleOfflineAfterSend
    ) {
        public boolean isBlocked() {
            return action == GhostPolicyAction.BLOCK || action == GhostPolicyAction.BLOCK_WITH_FAKE_READ;
        }
    }

    private static boolean isAndroidRuntime() {
        return ApplicationLoader.applicationContext != null;
    }

    private static void logDebug(String message) {
        if (isAndroidRuntime()) {
            FileLog.d(message);
        }
    }

    private static void logError(Throwable e) {
        if (isAndroidRuntime()) {
            FileLog.e(e);
        }
    }

    public static <T extends TLObject> T bypass(T request) {
        if (request != null) {
            bypassed.add(request);
        }
        return request;
    }

    public static void clearBypassedForTests() {
        bypassed.clear();
    }

    public static Long getDialogId(TLRPC.InputPeer peer) {
        if (peer == null) {
            return null;
        }
        long dialogId;
        if (peer.chat_id != 0) {
            dialogId = -peer.chat_id;
        } else if (peer.channel_id != 0) {
            dialogId = -peer.channel_id;
        } else {
            dialogId = peer.user_id;
        }

        return dialogId;
    }

    public static Long getDialogId(TLRPC.InputChannel peer) {
        if (peer == null) {
            return null;
        }
        return -peer.channel_id;
    }

    public static Long getDialogId(TLRPC.TL_inputEncryptedChat peer) {
        if (peer == null) {
            return null;
        }
        return DialogObject.makeEncryptedDialogId(peer.chat_id);
    }

    public static ConnectionsManager getConnectionsManager() {
        return ConnectionsManager.getInstance(UserConfig.selectedAccount);
    }

    public static MessagesController getMessagesController() {
        return MessagesController.getInstance(UserConfig.selectedAccount);
    }

    public static MessagesStorage getMessagesStorage() {
        return MessagesStorage.getInstance(UserConfig.selectedAccount);
    }

    public static void markReadOnServer(int messageId, TLRPC.InputPeer peer, boolean internal) {
        TLObject req;
        if (peer instanceof TLRPC.TL_inputPeerChannel) {
            TLRPC.TL_channels_readHistory request = new TLRPC.TL_channels_readHistory();
            request.channel = MessagesController.getInputChannel(peer);
            request.max_id = messageId;
            req = request;
        } else {
            TLRPC.TL_messages_readHistory request = new TLRPC.TL_messages_readHistory();
            request.peer = peer;
            request.max_id = messageId;
            req = request;
        }

        AyuState.setAllowReadPacket(true, 1);
        getConnectionsManager().sendRequest(req, (response, error) -> {
            if (error == null) {
                if (response instanceof TLRPC.TL_messages_affectedMessages res) {
                    getMessagesController().processNewDifferenceParams(-1, res.pts, -1, res.pts_count);
                }
                if (internal) {
                    logDebug("GhostMode: Read-after-send request completed.");
                }
                if (AyuConfig.getSendOfflinePacketAfterOnline() && !internal) {
                    Utilities.globalQueue.postRunnable(() -> performStatusRequest(true), OFFLINE_DELAY_MS);
                }
            }
        });
    }

    public static void markReadOnServer(MessageObject message, boolean internal) {
        int messageId = message.getId();
        long dialogId = message.getDialogId();
        TLRPC.EncryptedChat encryptedChat = getMessagesController().getEncryptedChat(DialogObject.getEncryptedChatId(dialogId));
        TLRPC.InputPeer inputPeer = getMessagesController().getInputPeer(message.messageOwner.peer_id);
        boolean readMessageContents = message.isVoice() || message.isRoundVideo();
        TLObject req;
        if (inputPeer instanceof TLRPC.TL_inputPeerChannel) {
            if (readMessageContents) {
                TLRPC.TL_channels_readMessageContents request = new TLRPC.TL_channels_readMessageContents();
                request.channel = MessagesController.getInputChannel(inputPeer);
                request.id.add(messageId);
                req = request;
            } else {
                TLRPC.TL_channels_readHistory request = new TLRPC.TL_channels_readHistory();
                request.channel = MessagesController.getInputChannel(inputPeer);
                request.max_id = messageId;
                req = request;
            }
        } else if (encryptedChat != null) {
            TLRPC.TL_messages_readEncryptedHistory request = new TLRPC.TL_messages_readEncryptedHistory();
            request.peer = new TLRPC.TL_inputEncryptedChat();
            request.peer.chat_id = encryptedChat.id;
            request.peer.access_hash = encryptedChat.access_hash;
            request.max_date = message.messageOwner.date != 0 ? message.messageOwner.date : getConnectionsManager().getCurrentTime();
            req = request;
        } else if (readMessageContents) {
            TLRPC.TL_messages_readMessageContents request = new TLRPC.TL_messages_readMessageContents();
            request.id.add(messageId);
            req = request;
        } else {
            TLRPC.TL_messages_readHistory request = new TLRPC.TL_messages_readHistory();
            request.peer = inputPeer;
            request.max_id = messageId;
            req = request;
        }

        AyuState.setAllowReadPacket(true, 1);
        getConnectionsManager().sendRequest(req, (response, error) -> {
            if (error == null) {
                if (response instanceof TLRPC.TL_messages_affectedMessages res) {
                    getMessagesController().processNewDifferenceParams(-1, res.pts, -1, res.pts_count);
                }
                if (internal) {
                    logDebug("GhostMode: Read-after-send request completed.");
                }
                if (AyuConfig.getSendOfflinePacketAfterOnline() && !internal) {
                    Utilities.globalQueue.postRunnable(() -> performStatusRequest(true), OFFLINE_DELAY_MS);
                }
            }
        });
    }

    public static void performStatusRequest(Boolean offline) {
        if (!isAndroidRuntime()) {
            return;
        }
        TL_account.updateStatus offlineRequest = new TL_account.updateStatus();
        offlineRequest.offline = offline;

        getConnectionsManager().sendRequest(offlineRequest, (response, error) -> logDebug("GhostMode: Status request completed."));
    }

    public static GhostRequestKind classifyRequest(TLObject object) {
        if (object == null) {
            return GhostRequestKind.OTHER;
        }
        if (object instanceof TLRPC.TL_messages_setTyping || object instanceof TLRPC.TL_messages_setEncryptedTyping) {
            return GhostRequestKind.TYPING;
        }
        if (object instanceof TLRPC.TL_messages_getMessagesViews) {
            return GhostRequestKind.GET_MESSAGES_VIEWS;
        }
        if (object instanceof TLRPC.TL_messages_readHistory
                || object instanceof TLRPC.TL_messages_readEncryptedHistory
                || object instanceof TLRPC.TL_messages_readDiscussion
                || object instanceof TLRPC.TL_messages_readMessageContents
                || object instanceof TLRPC.TL_channels_readMessageContents
                || object instanceof TLRPC.TL_channels_readHistory) {
            return GhostRequestKind.READ_MESSAGE;
        }
        if (isReadStoriesRequest(object)) {
            return GhostRequestKind.READ_STORIES;
        }
        if (object instanceof TL_account.updateStatus) {
            return GhostRequestKind.UPDATE_STATUS;
        }
        if (isMessageSendRequest(object)) {
            return GhostRequestKind.MESSAGE_SEND;
        }
        if (isOnlineRequest(object)) {
            return GhostRequestKind.ONLINE_ACTIVITY;
        }
        return GhostRequestKind.OTHER;
    }

    public static GhostPolicyDecision evaluateRequestPolicy(TLObject object) {
        return evaluateRequestPolicy(object, false);
    }

    public static GhostPolicyDecision evaluateRequestPolicy(TLObject object, boolean consumeBypass) {
        GhostRequestKind kind = classifyRequest(object);
        Long dialogId = extractDialogId(object);

        boolean isBypassed = object != null && (consumeBypass ? bypassed.remove(object) : bypassed.contains(object));
        if (isBypassed) {
            return new GhostPolicyDecision(kind, GhostPolicyAction.ALLOW, dialogId, true, false, false);
        }

        boolean readExcluded = dialogId != null && AyuGhostPreferences.getGhostModeReadExclusion(dialogId);
        boolean typingExcluded = dialogId != null && AyuGhostPreferences.getGhostModeTypingExclusion(dialogId);

        if (kind == GhostRequestKind.TYPING && !AyuConfig.getSendUploadProgress()) {
            if (!typingExcluded) {
                return new GhostPolicyDecision(kind, GhostPolicyAction.BLOCK, dialogId, false, false, false);
            }
        }

        if (kind == GhostRequestKind.GET_MESSAGES_VIEWS
                && object instanceof TLRPC.TL_messages_getMessagesViews views
                && views.increment
                && !AyuConfig.getSendReadMessagePackets()) {
            boolean allowRead = consumeBypass ? AyuState.getAllowReadPacket() : AyuState.peekAllowReadPacket();
            if (!readExcluded && !allowRead) {
                return new GhostPolicyDecision(kind, GhostPolicyAction.STRIP_VIEWS_INCREMENT, dialogId, false, false, false);
            }
        } else if (kind == GhostRequestKind.READ_MESSAGE && !AyuConfig.getSendReadMessagePackets()) {
            boolean allowRead = consumeBypass ? AyuState.getAllowReadPacket() : AyuState.peekAllowReadPacket();
            if (!readExcluded && !allowRead) {
                return new GhostPolicyDecision(kind, GhostPolicyAction.BLOCK_WITH_FAKE_READ, dialogId, false, false, false);
            }
        }

        if (kind == GhostRequestKind.READ_STORIES && (!AyuConfig.getSendReadStoriesPackets() || storyGhostSession)) {
            if (storyGhostSession || !readExcluded) {
                return new GhostPolicyDecision(kind, GhostPolicyAction.BLOCK, dialogId, false, false, false);
            }
        }

        if (kind == GhostRequestKind.UPDATE_STATUS && !AyuConfig.getSendOnlinePackets()) {
            return new GhostPolicyDecision(kind, GhostPolicyAction.FORCE_OFFLINE_STATUS, dialogId, false, false, false);
        }

        boolean scheduleReadAfterSend = AyuConfig.getMarkReadAfterSend()
                && !AyuConfig.getSendReadMessagePackets()
                && isMessageSendRequest(object)
                && extractPeerFromSendObject(object) != null
                && !readExcluded;

        boolean scheduleOfflineAfterSend = AyuConfig.getSendOfflinePacketAfterOnline()
                && isOnlineRequest(object)
                && !typingExcluded;

        return new GhostPolicyDecision(
                kind,
                GhostPolicyAction.ALLOW,
                dialogId,
                false,
                scheduleReadAfterSend,
                scheduleOfflineAfterSend
        );
    }

    public static InterceptResult interceptRequest(TLObject object, RequestDelegate onCompleteOrig) {
        GhostPolicyDecision decision = evaluateRequestPolicy(object, true);
        if (decision.bypassed()) {
            return InterceptResult.Proceed(onCompleteOrig);
        }

        switch (decision.action()) {
            case BLOCK -> {
                logDebug("GhostMode: Blocking " + decision.kind() + " request.");
                return InterceptResult.Blocked(onCompleteOrig);
            }
            case BLOCK_WITH_FAKE_READ -> {
                logDebug("GhostMode: Blocking read status request and sending fake response.");
                sendFakeReadResponse(onCompleteOrig);
                return InterceptResult.Blocked(onCompleteOrig);
            }
            case STRIP_VIEWS_INCREMENT -> {
                if (object instanceof TLRPC.TL_messages_getMessagesViews views) {
                    views.increment = false;
                }
            }
            case FORCE_OFFLINE_STATUS -> {
                if (object instanceof TL_account.updateStatus updateStatus) {
                    logDebug("GhostMode: Forcing offline status in updateStatus request.");
                    updateStatus.offline = true;
                }
            }
            case ALLOW -> {
            }
        }

        if (decision.scheduleReadAfterSend() && isAndroidRuntime()) {
            handleReadAfterSend(object);
        }

        RequestDelegate effectiveOnComplete = decision.scheduleOfflineAfterSend() && isAndroidRuntime()
                ? handleOfflineAfterSend(object, onCompleteOrig)
                : onCompleteOrig;

        return InterceptResult.Proceed(effectiveOnComplete);
    }

    private static void handleReadAfterSend(TLObject object) {
        TLRPC.InputPeer peer = extractPeerFromSendObject(object);
        if (peer == null) {
            return;
        }
        Long dialogId = getDialogId(peer);
        if (dialogId == null || AyuGhostPreferences.getGhostModeReadExclusion(dialogId)) {
            return;
        }
        getMessagesStorage().getStorageQueue().postRunnable(() ->
                getMessagesStorage().getDialogMaxMessageId(dialogId, maxId ->
                        markReadOnServer(maxId, peer, true)
                )
        );
    }

    private static RequestDelegate handleOfflineAfterSend(TLObject object, RequestDelegate onCompleteOrig) {
        Long dialogId = extractDialogId(object);
        if (dialogId != null && AyuGhostPreferences.getGhostModeTypingExclusion(dialogId)) {
            return onCompleteOrig;
        }
        logDebug("GhostMode: Wrapping callback for offline-after-send.");

        return (response, error) -> {
            if (onCompleteOrig != null) {
                Utilities.stageQueue.postRunnable(() -> onCompleteOrig.run(response, error));
            }

            logDebug("GhostMode: Scheduling delayed offline status update.");
            Utilities.globalQueue.postRunnable(() -> performStatusRequest(true), OFFLINE_DELAY_MS);
        };
    }

    public static Long extractDialogId(TLObject object) {
        if (object instanceof TLRPC.TL_messages_setTyping obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_setEncryptedTyping obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_readHistory obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_readEncryptedHistory obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_readDiscussion obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendMessage obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendMedia obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendMultiMedia obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_forwardMessages obj) {
            return getDialogId(obj.to_peer);
        } else if (object instanceof TLRPC.TL_messages_sendInlineBotResult obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendScheduledMessages obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_editMessage obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendEncrypted obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendEncryptedFile obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_messages_sendEncryptedService obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TL_stories.TL_stories_readStories obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TL_stories.TL_stories_incrementStoryViews obj) {
            return getDialogId(obj.peer);
        } else if (object instanceof TLRPC.TL_channels_readHistory obj) {
            return getDialogId(obj.channel);
        } else if (object instanceof TLRPC.TL_channels_readMessageContents obj) {
            return getDialogId(obj.channel);
        } else if (object instanceof TLRPC.TL_messages_getMessagesViews obj) {
            return getDialogId(obj.peer);
        }
        return null;
    }

    private static void sendFakeReadResponse(RequestDelegate onCompleteOrig) {
        if (onCompleteOrig == null) {
            return;
        }
        var fakeRes = new TLRPC.TL_messages_affectedMessages();
        fakeRes.pts = -1;
        fakeRes.pts_count = 0;
        if (!isAndroidRuntime()) {
            try {
                onCompleteOrig.run(fakeRes, null);
            } catch (Exception ignored) {
            }
            return;
        }
        Utilities.stageQueue.postRunnable(() -> {
            try {
                onCompleteOrig.run(fakeRes, null);
            } catch (Exception e) {
                logError(e);
            }
        });
    }

    private static TLRPC.InputPeer extractPeerFromSendObject(TLObject object) {
        if (object instanceof TLRPC.TL_messages_sendMessage obj) {
            return obj.peer;
        } else if (object instanceof TLRPC.TL_messages_sendMedia obj) {
            return obj.peer;
        } else if (object instanceof TLRPC.TL_messages_sendMultiMedia obj) {
            return obj.peer;
        } else if (object instanceof TLRPC.TL_messages_forwardMessages obj) {
            return obj.to_peer;
        } else if (object instanceof TLRPC.TL_messages_sendInlineBotResult obj) {
            return obj.peer;
        } else if (object instanceof TLRPC.TL_messages_sendScheduledMessages obj) {
            return obj.peer;
        } else if (object instanceof TLRPC.TL_messages_editMessage obj) {
            return obj.peer;
        }
        return null;
    }

    public static boolean isReadMessageRequest(TLObject object) {
        return object instanceof TLRPC.TL_messages_readHistory ||
                object instanceof TLRPC.TL_messages_readEncryptedHistory ||
                object instanceof TLRPC.TL_messages_readDiscussion ||
                object instanceof TLRPC.TL_messages_readMessageContents ||
                object instanceof TLRPC.TL_channels_readMessageContents ||
                object instanceof TLRPC.TL_channels_readHistory ||
                (object instanceof TLRPC.TL_messages_getMessagesViews obj && obj.increment);
    }

    public static boolean isReadStoriesRequest(TLObject object) {
        return object instanceof TL_stories.TL_stories_readStories ||
                object instanceof TL_stories.TL_stories_incrementStoryViews;
    }

    public static boolean isMessageSendRequest(TLObject object) {
        return object instanceof TLRPC.TL_messages_sendMessage ||
                object instanceof TLRPC.TL_messages_sendMedia ||
                object instanceof TLRPC.TL_messages_sendMultiMedia ||
                object instanceof TLRPC.TL_messages_forwardMessages ||
                object instanceof TLRPC.TL_messages_sendInlineBotResult ||
                object instanceof TLRPC.TL_messages_sendScheduledMessages;
    }

    public static boolean isOnlineRequest(TLObject object) {
        return isMessageSendRequest(object) ||
                object instanceof TLRPC.TL_messages_editMessage ||
                object instanceof TLRPC.TL_messages_sendEncrypted ||
                object instanceof TLRPC.TL_messages_sendEncryptedFile ||
                object instanceof TLRPC.TL_messages_sendEncryptedMultiMedia ||
                object instanceof TLRPC.TL_messages_sendEncryptedService;
    }

    public record InterceptResult(boolean blockRequest, RequestDelegate effectiveOnComplete) {

        public static InterceptResult Blocked(RequestDelegate originalOnComplete) {
            return new InterceptResult(true, originalOnComplete);
        }

        public static InterceptResult Proceed(RequestDelegate effectiveOnComplete) {
            return new InterceptResult(false, effectiveOnComplete);
        }
    }
}
