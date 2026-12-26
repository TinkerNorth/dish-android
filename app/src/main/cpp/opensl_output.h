// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstdint>
#include <memory>

#include "sound_thread.h"

namespace dish_screen {

// Plays through OpenSL ES, for Android 7 and 8. `deviceBurst` is what AudioManager says of the
// device's fast path, 0 when it says nothing. Null when the system has no OpenSL ES.
std::unique_ptr<SoundOutput> makeOpenSlOutput(uint32_t deviceBurst);

} // namespace dish_screen
