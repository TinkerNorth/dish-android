// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#if defined(__APPLE__)
#include <dispatch/dispatch.h>
#else
#if defined(__ANDROID__)
#include <dlfcn.h>
#endif
#include <errno.h>
#include <semaphore.h>
#include <time.h>
#endif

#include <atomic>
#include <cstdint>

namespace dish_hot {

// A worker thread's sleep. A producer posts the semaphore only after it sees the worker asleep, so
// a busy stream costs the producer one load per item and no system call; the worker re-checks for
// work after it has said it is going to sleep, so no item is left waiting for the next one.
class WorkerWake {
  public:
#if defined(__APPLE__)
    WorkerWake() noexcept : wake_(dispatch_semaphore_create(0)) {}
    ~WorkerWake() {
        if (wake_ != nullptr) dispatch_release(wake_);
    }
#else
    WorkerWake() noexcept { sem_init(&wake_, 0, 0); }
    ~WorkerWake() { sem_destroy(&wake_); }
#endif
    WorkerWake(const WorkerWake&) = delete;
    WorkerWake& operator=(const WorkerWake&) = delete;

    void notify() noexcept {
        if (sleeping_.load(std::memory_order_seq_cst) &&
            sleeping_.exchange(false, std::memory_order_seq_cst)) {
#if defined(__APPLE__)
            dispatch_semaphore_signal(wake_);
#else
            sem_post(&wake_);
#endif
        }
    }

    // hasWork reads, with seq_cst loads, whatever the producers publish before they notify.
    template <typename HasWork> void sleepUnless(HasWork&& hasWork) {
        sleeping_.store(true, std::memory_order_seq_cst);
        if (!hasWork()) {
#if defined(__APPLE__)
            dispatch_semaphore_wait(wake_, DISPATCH_TIME_FOREVER);
#else
            while (sem_wait(&wake_) != 0 && errno == EINTR) {}
#endif
        }
        sleeping_.store(false, std::memory_order_seq_cst);
    }

    // As sleepUnless, for no longer than timeoutMs. sem_timedwait takes its deadline on the
    // realtime clock, the one clock it takes on every platform this builds for, so a wall-clock
    // step stretches or cuts that one wait; the caller reads its own clock again on every wake.
    template <typename HasWork> void sleepUnlessFor(HasWork&& hasWork, const uint32_t timeoutMs) {
        sleeping_.store(true, std::memory_order_seq_cst);
        if (!hasWork()) {
#if defined(__APPLE__)
            const int64_t deltaNs =
                static_cast<int64_t>(timeoutMs) * static_cast<int64_t>(NSEC_PER_MSEC);
            dispatch_semaphore_wait(wake_, dispatch_time(DISPATCH_TIME_NOW, deltaNs));
#elif defined(__GLIBC__) && (__GLIBC__ > 2 || (__GLIBC__ == 2 && __GLIBC_MINOR__ >= 30))
            // glibc 2.30+ provides sem_clockwait directly, honoring _TIME_BITS=64 ABI redirection
            // (__sem_clockwait64) on 32-bit targets where dlsym("sem_clockwait") would bind 32-bit
            // time_t.
            const timespec deadline = clockAfter(CLOCK_MONOTONIC, timeoutMs);
            while (sem_clockwait(&wake_, CLOCK_MONOTONIC, &deadline) != 0 && errno == EINTR) {}
#elif defined(__ANDROID__)
            if (const SemClockWait clockWait = findSemClockWait(); clockWait != nullptr) {
                const timespec deadline = clockAfter(CLOCK_MONOTONIC, timeoutMs);
                while (clockWait(&wake_, CLOCK_MONOTONIC, &deadline) != 0 && errno == EINTR) {}
            } else {
                const timespec deadline = clockAfter(CLOCK_REALTIME, timeoutMs);
                while (sem_timedwait(&wake_, &deadline) != 0 && errno == EINTR) {}
            }
#else
            const timespec deadline = clockAfter(CLOCK_REALTIME, timeoutMs);
            while (sem_timedwait(&wake_, &deadline) != 0 && errno == EINTR) {}
#endif
        }
        sleeping_.store(false, std::memory_order_seq_cst);
    }

  private:
#if !defined(__APPLE__)
#if defined(__ANDROID__)
    using SemClockWait = int (*)(sem_t*, clockid_t, const timespec*);

    // Android Bionic added sem_clockwait at API 30; look it up at runtime so API 28/29 still run.
    static SemClockWait findSemClockWait() noexcept {
        static const auto found =
            reinterpret_cast<SemClockWait>(dlsym(RTLD_DEFAULT, "sem_clockwait"));
        return found;
    }
#endif

    static timespec clockAfter(const clockid_t clockId, const uint32_t ms) noexcept {
        constexpr int64_t kMsPerSecond = 1000;
        constexpr int64_t kNsPerMs = 1000000;
        constexpr int64_t kNsPerSecond = 1000000000;
        timespec now{};
        clock_gettime(clockId, &now);
        const int64_t ns = (int64_t)now.tv_nsec + (int64_t)(ms % kMsPerSecond) * kNsPerMs;
        timespec deadline{};
        deadline.tv_sec = now.tv_sec + (time_t)(ms / kMsPerSecond) + (time_t)(ns / kNsPerSecond);
        deadline.tv_nsec = (long)(ns % kNsPerSecond);
        return deadline;
    }

    sem_t wake_;
#else
    dispatch_semaphore_t wake_;
#endif
    std::atomic<bool> sleeping_{false};
};

} // namespace dish_hot
