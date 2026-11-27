#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

extern "C" {
void notrusted_srp_classify(const uint8_t *data, uint32_t length, int32_t *out_verdict, uint32_t *out_ctor, uint32_t *out_offset);
void notrusted_srp_describe(const uint8_t *data, uint32_t length, uint32_t ctor, void *ctx, void (*cb)(void *ctx, int32_t kind, int64_t value, const uint8_t *text, size_t text_len));
const uint32_t *notrusted_srp_protected_constructors(size_t *out_len);
const char *notrusted_srp_method_name(uint32_t ctor);
}

namespace SensitiveRequestPolicy {

enum class Verdict {
    Allow,
    Confirm,
    Reject
};

struct Classification {
    Verdict verdict;
    uint32_t constructor;
    uint32_t offset;
};

enum class DetailKind : int32_t {
    Recipient = 1,
    Chat = 2,
    User = 3,
    Bot = 4,
    Stars = 5,
    Grams = 6,
    Gift = 7,
    Form = 8,
    InvoiceHash = 9,
    GiftId = 10,
    Anonymous = 11,
    Upgrade = 12,
    GiftMessage = 13,
    SavedGiftId = 14
};

struct Detail {
    DetailKind kind;
    int64_t value;
    std::string text;
};

inline Classification classify(const uint8_t *data, uint32_t length) {
    int32_t verdict = 2;
    uint32_t ctor = 0;
    uint32_t offset = 0;
    notrusted_srp_classify(data, length, &verdict, &ctor, &offset);
    Verdict v = Verdict::Reject;
    if (verdict == 0) v = Verdict::Allow;
    else if (verdict == 1) v = Verdict::Confirm;
    return {v, ctor, offset};
}

inline std::vector<Detail> describe(const uint8_t *data, uint32_t length, uint32_t constructor) {
    std::vector<Detail> details;
    auto cb = [](void *ctx, int32_t kind, int64_t value, const uint8_t *text, size_t text_len) {
        auto *out = static_cast<std::vector<Detail> *>(ctx);
        std::string s = (text != nullptr && text_len > 0) ? std::string(reinterpret_cast<const char *>(text), text_len) : std::string();
        out->push_back({static_cast<DetailKind>(kind), value, std::move(s)});
    };
    notrusted_srp_describe(data, length, constructor, &details, cb);
    return details;
}

inline std::vector<uint32_t> protectedConstructors() {
    size_t len = 0;
    const uint32_t *ptr = notrusted_srp_protected_constructors(&len);
    if (ptr == nullptr || len == 0) return {};
    return std::vector<uint32_t>(ptr, ptr + len);
}

inline const char *methodName(uint32_t constructor) {
    return notrusted_srp_method_name(constructor);
}

}
