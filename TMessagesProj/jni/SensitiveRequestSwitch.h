#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

extern "C" {
bool notrusted_srs_init(const char *dir_ptr, size_t dir_len);
bool notrusted_srs_is_disabled();
int64_t notrusted_srs_disable_at();
int64_t notrusted_srs_schedule_disable();
void notrusted_srs_enforce();
}

namespace SensitiveRequestSwitch {

constexpr int64_t disableDelayMs = 6ll * 60 * 60 * 1000;

inline bool init(const std::string &directory) {
    return notrusted_srs_init(directory.data(), directory.size());
}

inline bool isDisabled() {
    return notrusted_srs_is_disabled();
}

inline int64_t disableAt() {
    return notrusted_srs_disable_at();
}

inline int64_t scheduleDisable() {
    return notrusted_srs_schedule_disable();
}

inline void enforce() {
    notrusted_srs_enforce();
}

}
