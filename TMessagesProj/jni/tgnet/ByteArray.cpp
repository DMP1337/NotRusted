/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include <stdlib.h>
#include "ByteArray.h"
#include "FileLog.h"

extern "C" {
uint8_t *notrusted_bytearray_alloc(uint32_t len);
uint8_t *notrusted_bytearray_copy(const uint8_t *src, uint32_t len);
void notrusted_bytearray_free(uint8_t *ptr, uint32_t len);
bool notrusted_bytearray_eq(const uint8_t *a, uint32_t a_len, const uint8_t *b, uint32_t b_len);
}

ByteArray::ByteArray() {
    bytes = nullptr;
    length = 0;
}

ByteArray::ByteArray(uint32_t len) {
    bytes = len > 0 ? notrusted_bytearray_alloc(len) : nullptr;
    if (len > 0 && bytes == nullptr) {
        if (LOGS_ENABLED) DEBUG_E("unable to allocate byte buffer %u", len);
        exit(1);
    }
    length = len;
}

ByteArray::ByteArray(ByteArray *byteArray) {
    length = byteArray->length;
    bytes = length > 0 ? notrusted_bytearray_copy(byteArray->bytes, length) : nullptr;
    if (length > 0 && bytes == nullptr) {
        if (LOGS_ENABLED) DEBUG_E("unable to allocate byte buffer %u", length);
        exit(1);
    }
}

ByteArray::ByteArray(uint8_t *buffer, uint32_t len) {
    length = len;
    bytes = len > 0 ? notrusted_bytearray_copy(buffer, len) : nullptr;
    if (len > 0 && bytes == nullptr) {
        if (LOGS_ENABLED) DEBUG_E("unable to allocate byte buffer %u", len);
        exit(1);
    }
}

ByteArray::~ByteArray() {
    if (bytes != nullptr) {
        notrusted_bytearray_free(bytes, length);
        bytes = nullptr;
    }
}

void ByteArray::alloc(uint32_t len) {
    if (bytes != nullptr) {
        notrusted_bytearray_free(bytes, length);
        bytes = nullptr;
    }
    bytes = len > 0 ? notrusted_bytearray_alloc(len) : nullptr;
    if (len > 0 && bytes == nullptr) {
        if (LOGS_ENABLED) DEBUG_E("unable to allocate byte buffer %u", len);
        exit(1);
    }
    length = len;
}

bool ByteArray::isEqualTo(ByteArray *byteArray) {
    return notrusted_bytearray_eq(byteArray->bytes, byteArray->length, bytes, length);
}
