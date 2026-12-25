// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <memory>

#include "platform_codec.h"

namespace dish_screen {

// The platform's decoder of that name (AMediaCodec, asynchronous). Null below Android 9, which has
// no asynchronous decoder for native code.
std::unique_ptr<PictureDecoder> makeCodecDecoder(PictureFormat format);

// The same decoder waited on, for Android 7 and 8. Throws when the system has no thread left.
std::unique_ptr<PictureDecoder> makeWaitingCodecDecoder(PictureFormat format);

} // namespace dish_screen
