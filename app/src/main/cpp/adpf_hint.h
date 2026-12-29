// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstddef>
#include <cstdint>

#ifdef __ANDROID__
#include <dlfcn.h>
#include <unistd.h>
#endif

namespace dish_screen {

// Optional Android Dynamic Performance Framework (ADPF, API 33+ NDK) hint session loaded via dlsym
// so minSdk 24 stays cleanly linkable and decode/present threads receive real CPU frequency hints
// instead of clock-capping setSustainedPerformanceMode(true).
class AdpfHintSession {
  public:
    AdpfHintSession() noexcept = default;
    ~AdpfHintSession() { close(); }
    AdpfHintSession(const AdpfHintSession&) = delete;
    AdpfHintSession& operator=(const AdpfHintSession&) = delete;

    void startForCurrentThread(const int64_t targetDurationNs) noexcept {
#ifdef __ANDROID__
        if (session_ != nullptr || targetDurationNs <= 0) return;
        const Api& api = loadApi();
        if (!api.available) return;
        void* const mgr = api.getManager();
        if (mgr == nullptr) return;
        const auto tid = static_cast<int32_t>(gettid());
        session_ = api.createSession(mgr, &tid, 1, targetDurationNs);
#else
        static_cast<void>(targetDurationNs);
#endif
    }

    void reportActualWorkDuration(const int64_t actualDurationNs) noexcept {
#ifdef __ANDROID__
        if (session_ == nullptr || actualDurationNs <= 0) return;
        const Api& api = loadApi();
        if (api.reportActual != nullptr) api.reportActual(session_, actualDurationNs);
#else
        static_cast<void>(actualDurationNs);
#endif
    }

    void updateTargetWorkDuration(const int64_t targetDurationNs) noexcept {
#ifdef __ANDROID__
        if (session_ == nullptr || targetDurationNs <= 0) return;
        const Api& api = loadApi();
        if (api.updateTarget != nullptr) api.updateTarget(session_, targetDurationNs);
#else
        static_cast<void>(targetDurationNs);
#endif
    }

    void close() noexcept {
#ifdef __ANDROID__
        if (session_ == nullptr) return;
        const Api& api = loadApi();
        if (api.closeSession != nullptr) api.closeSession(session_);
        session_ = nullptr;
#endif
    }

  private:
#ifdef __ANDROID__
    struct Api {
        void* (*getManager)() = nullptr;
        void* (*createSession)(void*, const int32_t*, size_t, int64_t) = nullptr;
        int (*reportActual)(void*, int64_t) = nullptr;
        int (*updateTarget)(void*, int64_t) = nullptr;
        void (*closeSession)(void*) = nullptr;
        bool available = false;
    };

    static const Api& loadApi() noexcept {
        static const Api loaded = [] {
            Api a;
            void* const lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
            if (lib == nullptr) return a;
            a.getManager = reinterpret_cast<void* (*)()>(dlsym(lib, "APerformanceHint_getManager"));
            a.createSession = reinterpret_cast<void* (*)(void*, const int32_t*, size_t, int64_t)>(
                dlsym(lib, "APerformanceHint_createSession"));
            a.reportActual = reinterpret_cast<int (*)(void*, int64_t)>(
                dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
            a.updateTarget = reinterpret_cast<int (*)(void*, int64_t)>(
                dlsym(lib, "APerformanceHint_updateTargetWorkDuration"));
            a.closeSession =
                reinterpret_cast<void (*)(void*)>(dlsym(lib, "APerformanceHint_closeSession"));
            a.available = a.getManager != nullptr && a.createSession != nullptr &&
                          a.reportActual != nullptr && a.closeSession != nullptr;
            return a;
        }();
        return loaded;
    }

    void* session_ = nullptr;
#endif
};

} // namespace dish_screen
