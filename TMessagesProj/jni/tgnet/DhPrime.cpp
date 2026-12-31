/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include <vector>
#include "DhPrime.h"

extern "C" bool notrusted_is_good_prime(const uint8_t *p, uint32_t p_len, uint32_t g);

bool isGoodDhPrime(BIGNUM *p, uint32_t g) {
    if (p == nullptr || g < 2 || g > 7) {
        return false;
    }
    int numBytes = BN_num_bytes(p);
    if (numBytes <= 0 || numBytes > 512) {
        return false;
    }
    std::vector<uint8_t> buf((size_t) numBytes);
    int written = BN_bn2bin(p, buf.data());
    if (written <= 0) {
        return false;
    }
    return notrusted_is_good_prime(buf.data(), (uint32_t) written, g);
}
