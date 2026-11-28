/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include "ConnectionSession.h"
#include "MTProtoScheme.h"
#include "ConnectionsManager.h"
#include "NativeByteBuffer.h"

extern "C" {
bool notrusted_random_bytes(uint8_t *buf, uint32_t len);
void *notrusted_session_create();
void notrusted_session_free(void *ptr);
void notrusted_session_recreate(void *ptr, int64_t new_session_id);
void notrusted_session_set_id(void *ptr, int64_t id);
int64_t notrusted_session_get_id(void *ptr);
uint32_t notrusted_session_next_seqno(void *ptr, bool increment);
int32_t notrusted_session_is_msg_processed(void *ptr, int64_t msg_id);
void notrusted_session_add_processed_msg(void *ptr, int64_t msg_id);
bool notrusted_session_has_to_confirm(void *ptr);
void notrusted_session_add_to_confirm(void *ptr, int64_t msg_id);
void notrusted_session_drain_to_confirm(void *ptr, int64_t **out_ptr, uint32_t *out_len);
void notrusted_session_free_i64_slice(int64_t *ptr, uint32_t len);
bool notrusted_session_is_session_processed(void *ptr, int64_t sid);
void notrusted_session_add_processed_session(void *ptr, int64_t sid);
}

ConnectionSession::ConnectionSession(int32_t instance) {
    instanceNum = instance;
    rustSession = notrusted_session_create();
}

ConnectionSession::~ConnectionSession() {
    notrusted_session_free(rustSession);
    rustSession = nullptr;
}

void ConnectionSession::recreateSession() {
    int64_t newSessionId;
    notrusted_random_bytes((uint8_t *) &newSessionId, 8);
#if USE_DEBUG_SESSION
    newSessionId = (0xabcd000000000000L | (newSessionId & 0x0000ffffffffffffL));
#endif
    notrusted_session_recreate(rustSession, newSessionId);
}

void ConnectionSession::genereateNewSessionId() {
    int64_t newSessionId;
    notrusted_random_bytes((uint8_t *) &newSessionId, 8);
#if USE_DEBUG_SESSION
    newSessionId = (0xabcd000000000000L | (newSessionId & 0x0000ffffffffffffL));
#endif
    notrusted_session_set_id(rustSession, newSessionId);
}

void ConnectionSession::setSessionId(int64_t id) {
    notrusted_session_set_id(rustSession, id);
}

int64_t ConnectionSession::getSessionId() {
    return notrusted_session_get_id(rustSession);
}

uint32_t ConnectionSession::generateMessageSeqNo(bool increment) {
    return notrusted_session_next_seqno(rustSession, increment);
}

int32_t ConnectionSession::isMessageIdProcessed(int64_t messageId) {
    return notrusted_session_is_msg_processed(rustSession, messageId);
}

void ConnectionSession::addProcessedMessageId(int64_t messageId) {
    notrusted_session_add_processed_msg(rustSession, messageId);
}

bool ConnectionSession::hasMessagesToConfirm() {
    return notrusted_session_has_to_confirm(rustSession);
}

void ConnectionSession::addMessageToConfirm(int64_t messageId) {
    notrusted_session_add_to_confirm(rustSession, messageId);
}

NetworkMessage *ConnectionSession::generateConfirmationRequest() {
    int64_t *rawIds = nullptr;
    uint32_t count = 0;
    notrusted_session_drain_to_confirm(rustSession, &rawIds, &count);
    if (rawIds == nullptr || count == 0) {
        return nullptr;
    }

    TL_msgs_ack *msgAck = new TL_msgs_ack();
    msgAck->msg_ids.insert(msgAck->msg_ids.begin(), rawIds, rawIds + count);
    notrusted_session_free_i64_slice(rawIds, count);

    NativeByteBuffer os(true);
    msgAck->serializeToStream(&os);
    NetworkMessage *networkMessage = new NetworkMessage();
    networkMessage->message = std::unique_ptr<TL_message>(new TL_message);
    networkMessage->message->msg_id = ConnectionsManager::getInstance(instanceNum).generateMessageId();
    networkMessage->message->seqno = generateMessageSeqNo(false);
    networkMessage->message->bytes = os.capacity();
    networkMessage->message->body = std::unique_ptr<TLObject>(msgAck);
    return networkMessage;
}

bool ConnectionSession::isSessionProcessed(int64_t sessionId) {
    return notrusted_session_is_session_processed(rustSession, sessionId);
}

void ConnectionSession::addProcessedSession(int64_t sessionId) {
    notrusted_session_add_processed_session(rustSession, sessionId);
}
