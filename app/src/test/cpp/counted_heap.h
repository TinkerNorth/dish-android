// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Counts what each thread role takes from the heap: linking counted_heap.cpp into a test replaces
// its operator new. Only in the DISH_LOCK_STATS build, where a thread knows its role.

#pragma once

#include <cstdint>

#include "tracked_mutex.h"

namespace counted_heap {

uint64_t takenBy(ThreadRole role);

} // namespace counted_heap
