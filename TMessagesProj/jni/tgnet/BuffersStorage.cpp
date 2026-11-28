/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include "BuffersStorage.h"
#include "FileLog.h"
#include "NativeByteBuffer.h"

extern "C" {
void *notrusted_pool_create();
void *notrusted_pool_pop(void *pool, uint32_t size, uint32_t *out_bucket_cap);
int32_t notrusted_pool_push(void *pool, uint32_t capacity, void *buf);
}

BuffersStorage &BuffersStorage::getInstance() {
    static BuffersStorage instance(true);
    return instance;
}

BuffersStorage::BuffersStorage(bool threadSafe) {
    (void) threadSafe;
    rustPool = notrusted_pool_create();
    for (uint32_t a = 0; a < 4; a++) {
        notrusted_pool_push(rustPool, 8, new NativeByteBuffer((uint32_t) 8));
    }
    for (uint32_t a = 0; a < 5; a++) {
        notrusted_pool_push(rustPool, 128, new NativeByteBuffer((uint32_t) 128));
    }
}

NativeByteBuffer *BuffersStorage::getFreeBuffer(uint32_t size) {
    uint32_t byteCount = 0;
    NativeByteBuffer *buffer = (NativeByteBuffer *) notrusted_pool_pop(rustPool, size, &byteCount);
    if (buffer == nullptr) {
        uint32_t allocSize = byteCount > 0 ? byteCount : size;
        buffer = new NativeByteBuffer(allocSize);
        if (byteCount > 0 && LOGS_ENABLED) DEBUG_D("create new %u buffer", allocSize);
    }
    if (buffer != nullptr) {
        buffer->limit(size);
        buffer->rewind();
    }
    return buffer;
}

void BuffersStorage::reuseFreeBuffer(NativeByteBuffer *buffer) {
    if (buffer == nullptr) {
        return;
    }
    uint32_t capacity = buffer->capacity();
    if (!notrusted_pool_push(rustPool, capacity, buffer)) {
        if (LOGS_ENABLED) DEBUG_D("too much %d buffers", capacity);
        delete buffer;
    }
}
