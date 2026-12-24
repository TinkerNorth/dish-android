// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#if defined(__linux__)
#include <pthread.h>
#include <sys/resource.h>
#endif

#include "tracked_mutex.h"

namespace dish_screen {

// Android's THREAD_PRIORITY_URGENT_AUDIO, as the input threads take (thread_priority.h).
inline constexpr int VIEWER_NICE = -19;

// What each of the viewer's threads does first: its role in the lock laws, a name a trace can show
// (15 characters at most), and the priority of sound. A system that denies the priority leaves the
// default one, which costs latency and nothing else.
inline void enterViewerThread(const char* name, const ThreadRole role) noexcept {
    setThreadRole(role);
#if defined(__linux__)
    pthread_setname_np(pthread_self(), name);
    setpriority(PRIO_PROCESS, 0, VIEWER_NICE);
#else
    static_cast<void>(name);
#endif
}

} // namespace dish_screen
