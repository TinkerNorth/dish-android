// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <memory>

#include "sound_thread.h"

namespace dish_screen {

// Plays through AAudio in its low-latency mode. Null where the system has no AAudio, which is below
// the Android version the screen needs.
std::unique_ptr<SoundOutput> makeAAudioOutput();

} // namespace dish_screen
