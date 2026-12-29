// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>

// Pure host-testable USB transfer and interrupt-URB ring abstraction. Android/Linux implements it
// over usbdevfs (usb_transport_linux.cpp); host CTest supplies a recording fake to prove all
// init/feedback/probe/Switch-handshake/pipeline logic without kernel hardware.
namespace dish_usb {

struct ControlTransfer {
    uint8_t requestType = 0;
    uint8_t request = 0;
    uint16_t value = 0;
    uint16_t index = 0;
    uint8_t* data = nullptr;
    uint16_t length = 0;
    unsigned timeoutMs = 250;
};

struct TransferResult {
    // Non-negative byte count on success, or -1 on error (with `err` set to errno).
    int32_t bytes = -1;
    int32_t err = 0;
};

enum class UrbStatus : uint8_t {
    Ok,
    Again,
    Disconnected,
    Error,
};

struct ReapedUrb {
    UrbStatus status = UrbStatus::Again;
    // Kernel URB completion status (0 on success, negative errno on error).
    int32_t rawStatus = 0;
    const uint8_t* data = nullptr;
    size_t length = 0;
    int slotIndex = -1;
};

// What one wait on the URB descriptor came back with. Idle covers both a timeout and EINTR.
enum class PollOutcome : uint8_t { Ready, Idle, Stop };

class UsbTransport {
  public:
    virtual ~UsbTransport() = default;

    // Optional identifier for platform log lines once a synthetic device id is assigned.
    virtual void setLogDeviceId(int32_t /*deviceId*/) noexcept {}

    virtual bool claimInterface(int interfaceNumber) = 0;
    virtual void releaseAndReattach(int interfaceNumber) = 0;
    virtual void close() = 0;

    // Synchronous control / bulk-or-interrupt transfers (used by attach, init, teardown, and the
    // dedicated output worker).
    virtual TransferResult controlTransfer(const ControlTransfer& xfer) = 0;
    virtual TransferResult bulkOut(uint8_t epOut, const uint8_t* data, size_t len,
                                   unsigned timeoutMs) = 0;
    virtual TransferResult bulkIn(uint8_t epIn, uint8_t* buf, size_t cap, unsigned timeoutMs) = 0;

    // Sleeps between retries or GIP init packets; fakes advance deterministic clocks with 0 wait.
    virtual void sleepUs(unsigned micros) = 0;

    // Async interrupt-IN URB ring lifecycle driven by the UsbPoller thread.
    virtual int startReadRing(uint8_t epIn, uint16_t maxPacket) = 0;
    virtual PollOutcome waitForRead(int timeoutMs, const std::atomic<bool>& stop) = 0;
    virtual ReapedUrb reapRead() = 0;
    virtual bool resubmitRead(int slotIndex) = 0;
    virtual void discardAndDrainReads() = 0;
};

} // namespace dish_usb
