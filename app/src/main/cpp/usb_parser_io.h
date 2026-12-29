// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <cstddef>
#include <cstdint>

#include "usb_hid_descriptor.h"
#include "usb_parsers.h"
#include "usb_transport.h"

// Pure host-testable USB init, teardown, feedback output, and feature-report transfer wrappers
// built over dish_usb::UsbTransport (zero OS or Android headers).
namespace usbparsers {

// Writes one SwitchStart step to the OUT endpoint, recording the write's verdict.
bool runSwitchStartStep(dish_usb::UsbTransport& transport, uint8_t epOut, SwitchStartStep step,
                        int64_t atMs, WriteVerdict& verdict);

// One OUT report on the interrupt endpoint; nothing to write is a refusal, not a no-op.
bool writeOutReport(dish_usb::UsbTransport& transport, uint8_t epOut, const uint8_t* buf, size_t n);

// Sends the attach-time init sequence InitKind names over the claimed interface; verdict is the
// sequence's last write, or the one it stopped at.
bool runInit(dish_usb::UsbTransport& transport, int interfaceNumber, uint8_t epOut, InitKind init,
             int64_t atMs, WriteVerdict& verdict);

// Undoes runInit's device-side changes. No-op for families that never changed the device, and for
// the Steam Controller (2026), whose own watchdog restores lizard mode once the settings stop.
void runTeardown(dish_usb::UsbTransport& transport, int interfaceNumber, Parser p);

// Asks a receiver slot what it holds (buildReceiverStateRequest); its answer arrives as a report.
bool runReceiverStateRequest(dish_usb::UsbTransport& transport, int interfaceNumber, Parser p);

// Re-sends the settings refreshDue owes: the Steam Controller (2026)'s lizard switch, once.
bool runSettingsRefresh(dish_usb::UsbTransport& transport, int interfaceNumber, Parser p);

// Output wrappers over the feedback builders, each answering its write's verdict. Refuses a device
// with no route before mutating FeedbackState.
WriteVerdict runMergedRumble(dish_usb::UsbTransport& transport, int interfaceNumber, uint8_t epOut,
                             Parser p, FeedbackState& st, uint8_t seq, int64_t atMs);
WriteVerdict runLightbar(dish_usb::UsbTransport& transport, uint8_t epOut, Parser p,
                         FeedbackState& st, uint8_t r, uint8_t g, uint8_t b, int64_t atMs);
WriteVerdict runPlayerLeds(dish_usb::UsbTransport& transport, uint8_t epOut, Parser p,
                           const FeedbackState& st, uint8_t ledMask, uint8_t seq, int64_t atMs);
WriteVerdict runTriggerEffects(dish_usb::UsbTransport& transport, uint8_t epOut, Parser p,
                               const FeedbackState& st,
                               const uint8_t left[TRIGGER_EFFECT_BLOCK_LEN],
                               const uint8_t right[TRIGGER_EFFECT_BLOCK_LEN], int64_t atMs);
WriteVerdict runMicMuteLed(dish_usb::UsbTransport& transport, uint8_t epOut, Parser p,
                           FeedbackState& st, uint8_t state, int64_t atMs);

// Best-effort control-pipe descriptor & feature-report readers used at attach time.
bool fetchHidLayout(dish_usb::UsbTransport& transport, int interfaceNumber, usbhid::HidLayout& out);
int32_t readFeatureReport(dish_usb::UsbTransport& transport, int interfaceNumber, uint8_t reportId,
                          uint8_t* buf, size_t cap);
bool fetchPsCalibration(dish_usb::UsbTransport& transport, int interfaceNumber, uint8_t reportId,
                        PsImuCalib& out);
bool fetchDs5FirmwareInfo(dish_usb::UsbTransport& transport, int interfaceNumber,
                          Ds5FirmwareInfo& out);

} // namespace usbparsers
