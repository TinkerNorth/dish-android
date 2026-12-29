// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <memory>

#include "usb_transport.h"

namespace dish_usb {

// Creates a Linux/Android usbdevfs UsbTransport owning `fd` (closed on close() or destruction).
std::unique_ptr<UsbTransport> makeLinuxUsbTransport(int fd);

} // namespace dish_usb
