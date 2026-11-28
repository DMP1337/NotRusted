/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include "ByteStream.h"
#include "NativeByteBuffer.h"

extern "C" {
void *notrusted_bytestream_create();
void notrusted_bytestream_free(void *ptr);
void notrusted_bytestream_append(void *ptr, void *buf);
uint32_t notrusted_bytestream_len(void *ptr);
void *notrusted_bytestream_get_at(void *ptr, uint32_t idx);
void *notrusted_bytestream_pop_front(void *ptr);
void notrusted_bytestream_clear(void *ptr);
}

ByteStream::ByteStream() {
    rustQueue = notrusted_bytestream_create();
}

ByteStream::~ByteStream() {
    notrusted_bytestream_free(rustQueue);
    rustQueue = nullptr;
}

void ByteStream::append(NativeByteBuffer *buffer) {
    if (buffer == nullptr) {
        return;
    }
    notrusted_bytestream_append(rustQueue, buffer);
}

bool ByteStream::hasData() {
    uint32_t size = notrusted_bytestream_len(rustQueue);
    for (uint32_t a = 0; a < size; a++) {
        auto *buf = (NativeByteBuffer *) notrusted_bytestream_get_at(rustQueue, a);
        if (buf != nullptr && buf->hasRemaining()) {
            return true;
        }
    }
    return false;
}

void ByteStream::get(NativeByteBuffer *dst) {
    if (dst == nullptr) {
        return;
    }
    uint32_t size = notrusted_bytestream_len(rustQueue);
    for (uint32_t a = 0; a < size; a++) {
        auto *buffer = (NativeByteBuffer *) notrusted_bytestream_get_at(rustQueue, a);
        if (buffer == nullptr) {
            continue;
        }
        if (buffer->remaining() > dst->remaining()) {
            dst->writeBytes(buffer->bytes(), buffer->position(), dst->remaining());
            break;
        }
        dst->writeBytes(buffer->bytes(), buffer->position(), buffer->remaining());
        if (!dst->hasRemaining()) {
            break;
        }
    }
}

void ByteStream::discard(uint32_t count) {
    while (count > 0) {
        auto *buffer = (NativeByteBuffer *) notrusted_bytestream_get_at(rustQueue, 0);
        if (buffer == nullptr) {
            break;
        }
        uint32_t remaining = buffer->remaining();
        if (count < remaining) {
            buffer->position(buffer->position() + count);
            break;
        }
        buffer->reuse();
        notrusted_bytestream_pop_front(rustQueue);
        count -= remaining;
    }
}

void ByteStream::clean() {
    uint32_t size = notrusted_bytestream_len(rustQueue);
    if (size == 0) {
        return;
    }
    for (uint32_t a = 0; a < size; a++) {
        auto *buffer = (NativeByteBuffer *) notrusted_bytestream_get_at(rustQueue, a);
        if (buffer != nullptr) {
            buffer->reuse();
        }
    }
    notrusted_bytestream_clear(rustQueue);
}
