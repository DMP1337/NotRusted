#pragma once

#include <cstdint>

extern "C" {
void *notrusted_budget_create(bool premium);
void notrusted_budget_free(void *ptr);
void notrusted_budget_account(void *ptr, uint32_t dc, bool small, uint32_t bytes);
bool notrusted_budget_acquire(void *ptr, uint32_t dc, bool small, uint32_t bytes);
}

// Rebuilt from running requests on each scheduling pass, so cancellation,
// retries and DC migration cannot leak reservations.
class DownloadRequestBudget {
public:
    explicit DownloadRequestBudget(bool premium) : rustBudget(notrusted_budget_create(premium)) {
    }

    ~DownloadRequestBudget() {
        notrusted_budget_free(rustBudget);
        rustBudget = nullptr;
    }

    DownloadRequestBudget(const DownloadRequestBudget &) = delete;
    DownloadRequestBudget &operator=(const DownloadRequestBudget &) = delete;

    void account(uint32_t dc, bool small, uint32_t bytes) {
        notrusted_budget_account(rustBudget, dc, small, bytes);
    }

    bool acquire(uint32_t dc, bool small, uint32_t bytes) {
        return notrusted_budget_acquire(rustBudget, dc, small, bytes);
    }

private:
    void *rustBudget = nullptr;
};
