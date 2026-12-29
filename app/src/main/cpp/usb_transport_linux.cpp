// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Thin Linux/Android usbdevfs adapter implementing dish_usb::UsbTransport.

#include "usb_transport_linux.h"

#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <array>
#include <cstring>
#include <vector>

#include "log_port.h"
#include "tracked_mutex.h"

namespace dish_usb {

namespace {

// Number of URBs kept in flight per device. Two eliminates the gap between REAP and the next
// SUBMIT for any HID gamepad we target (highest declared bInterval is 1 ms).
constexpr int kInFlightUrbs = 2;

// usbdevfs_urb carries a trailing flexible array (iso_frame_desc[]), so it cannot be embedded as
// a value inside another struct. Hold a separate heap-allocated urb per slot via unique_ptr.
struct UrbSlot {
    std::unique_ptr<usbdevfs_urb> urb;
    std::vector<uint8_t> buf;
    bool pending = false;
};

class LinuxUsbTransport final : public UsbTransport {
  public:
    explicit LinuxUsbTransport(const int fd) : fd_(fd) {}

    ~LinuxUsbTransport() override { close(); }

    LinuxUsbTransport(const LinuxUsbTransport&) = delete;
    LinuxUsbTransport& operator=(const LinuxUsbTransport&) = delete;

    void setLogDeviceId(const int32_t deviceId) noexcept override { deviceId_ = deviceId; }

    // Kotlin has already called UsbDeviceConnection.claimInterface(force=true); CLAIMINTERFACE is
    // idempotent (EBUSY if already held by our process, which is fine).
    bool claimInterface(const int interfaceNumber) override {
        if (interfaceNumber < 0) return true;
        auto iface = static_cast<unsigned int>(interfaceNumber);
        if (ioctl(fd_, USBDEVFS_CLAIMINTERFACE, &iface) >= 0 || errno == EBUSY) return true;
        dish_log::error("CLAIMINTERFACE %d failed: %s", interfaceNumber, std::strerror(errno));
        return false;
    }

    // Release our claim and re-bind the kernel HID driver detached by force-claim so Android
    // re-enumerates the framework InputDevice without requiring a physical replug.
    void releaseAndReattach(const int interfaceNumber) override {
        if (fd_ < 0 || interfaceNumber < 0) return;
        auto iface = static_cast<unsigned int>(interfaceNumber);
        ioctl(fd_, USBDEVFS_RELEASEINTERFACE, &iface);
        usbdevfs_ioctl reattach{};
        reattach.ifno = interfaceNumber;
        reattach.ioctl_code = USBDEVFS_CONNECT;
        reattach.data = nullptr;
        if (ioctl(fd_, USBDEVFS_IOCTL, &reattach) < 0) {
            dish_log::error("USBDEVFS_CONNECT re-attach iface %d failed: %s", interfaceNumber,
                            std::strerror(errno));
        }
    }

    void close() override {
        if (fd_ >= 0) {
            ::close(fd_);
            fd_ = -1;
        }
    }

    TransferResult controlTransfer(const ControlTransfer& xfer) override {
        if (fd_ < 0) return {-1, EBADF};
        usbdevfs_ctrltransfer ct{};
        ct.bRequestType = xfer.requestType;
        ct.bRequest = xfer.request;
        ct.wValue = xfer.value;
        ct.wIndex = xfer.index;
        ct.wLength = xfer.length;
        ct.timeout = xfer.timeoutMs;
        ct.data = xfer.data;
        blockingRegion("usb.control");
        const int n = ioctl(fd_, USBDEVFS_CONTROL, &ct);
        if (n < 0) return {-1, errno};
        return {n, 0};
    }

    TransferResult bulkOut(const uint8_t epOut, const uint8_t* const data, const size_t len,
                           const unsigned timeoutMs) override {
        if (fd_ < 0) return {-1, EBADF};
        if (epOut == 0) return {-1, EINVAL};
        usbdevfs_bulktransfer xfer{};
        xfer.ep = epOut;
        xfer.len = static_cast<unsigned int>(len);
        xfer.timeout = timeoutMs;
        xfer.data = const_cast<uint8_t*>(data);
        blockingRegion("usb.bulk");
        const int n = ioctl(fd_, USBDEVFS_BULK, &xfer);
        if (n < 0) return {-1, errno};
        return {n, 0};
    }

    TransferResult bulkIn(const uint8_t epIn, uint8_t* const buf, const size_t cap,
                          const unsigned timeoutMs) override {
        if (fd_ < 0) return {-1, EBADF};
        usbdevfs_bulktransfer xfer{};
        xfer.ep = epIn;
        xfer.len = static_cast<unsigned int>(cap);
        xfer.timeout = timeoutMs;
        xfer.data = buf;
        const int n = ioctl(fd_, USBDEVFS_BULK, &xfer);
        if (n < 0) return {-1, errno};
        return {n, 0};
    }

    void sleepUs(const unsigned micros) override { usleep(micros); }

    int startReadRing(const uint8_t epIn, const uint16_t maxPacket) override {
        epIn_ = epIn;
        const size_t packetBytes = maxPacket == 0 ? 64U : static_cast<size_t>(maxPacket);
        for (size_t i = 0; i < slots_.size(); ++i) {
            slots_[i] = std::make_unique<UrbSlot>();
            slots_[i]->urb = std::make_unique<usbdevfs_urb>();
            slots_[i]->buf.resize(packetBytes);
            slots_[i]->pending = false;
        }
        int submitted = 0;
        for (int i = 0; i < kInFlightUrbs; ++i) {
            if (!resubmitRead(i)) break;
            ++submitted;
        }
        return submitted;
    }

    PollOutcome waitForRead(const int timeoutMs, const std::atomic<bool>& stop) override {
        pollfd pfd{};
        pfd.fd = fd_;
        pfd.events = POLLOUT;
        const int pr = poll(&pfd, 1, timeoutMs);
        if (stop.load(std::memory_order_relaxed)) return PollOutcome::Stop;
        if (pr > 0) return PollOutcome::Ready;
        if (pr == 0 || errno == EINTR) return PollOutcome::Idle;
        dish_log::error("dev=%d poll failed: %s", deviceId_, std::strerror(errno));
        return PollOutcome::Stop;
    }

    ReapedUrb reapRead() override {
        usbdevfs_urb* reaped = nullptr;
        const int r = ioctl(fd_, USBDEVFS_REAPURBNDELAY, &reaped);
        if (r < 0) {
            if (errno == EAGAIN) return ReapedUrb{UrbStatus::Again, 0, nullptr, 0, -1};
            dish_log::error("dev=%d REAPURB failed: %s", deviceId_, std::strerror(errno));
            return ReapedUrb{UrbStatus::Error, -errno, nullptr, 0, -1};
        }
        if (reaped == nullptr) return ReapedUrb{UrbStatus::Again, 0, nullptr, 0, -1};

        int slotIndex = -1;
        for (int i = 0; i < kInFlightUrbs; ++i) {
            if (slots_[static_cast<size_t>(i)] &&
                slots_[static_cast<size_t>(i)]->urb.get() == reaped) {
                slotIndex = i;
                break;
            }
        }
        if (slotIndex < 0) return ReapedUrb{UrbStatus::Again, 0, nullptr, 0, -1};

        UrbSlot& slot = *slots_[static_cast<size_t>(slotIndex)];
        slot.pending = false;
        if (reaped->status == -ENODEV) {
            dish_log::info("dev=%d disappeared (ENODEV), exiting poll loop", deviceId_);
            return ReapedUrb{UrbStatus::Disconnected, reaped->status, nullptr, 0, slotIndex};
        }
        const size_t len =
            reaped->actual_length > 0 ? static_cast<size_t>(reaped->actual_length) : 0U;
        return ReapedUrb{UrbStatus::Ok, reaped->status, slot.buf.data(), len, slotIndex};
    }

    bool resubmitRead(const int slotIndex) override {
        if (slotIndex < 0 || slotIndex >= kInFlightUrbs) return false;
        UrbSlot* const slot = slots_[static_cast<size_t>(slotIndex)].get();
        if (slot == nullptr || !slot->urb) return false;
        std::memset(slot->urb.get(), 0, sizeof(*slot->urb));
        slot->urb->type = USBDEVFS_URB_TYPE_INTERRUPT;
        slot->urb->endpoint = epIn_;
        slot->urb->buffer = slot->buf.data();
        slot->urb->buffer_length = static_cast<int>(slot->buf.size());
        if (ioctl(fd_, USBDEVFS_SUBMITURB, slot->urb.get()) < 0) {
            dish_log::error("dev=%d SUBMITURB(ep=0x%02X) failed: %s", deviceId_, epIn_,
                            std::strerror(errno));
            return false;
        }
        slot->pending = true;
        return true;
    }

    void discardAndDrainReads() override {
        int pendingCount = 0;
        for (const std::unique_ptr<UrbSlot>& slot : slots_) {
            if (!slot || !slot->pending) continue;
            ioctl(fd_, USBDEVFS_DISCARDURB, slot->urb.get());
            ++pendingCount;
        }
        while (pendingCount > 0) {
            usbdevfs_urb* dummy = nullptr;
            if (ioctl(fd_, USBDEVFS_REAPURB, &dummy) < 0) break;
            --pendingCount;
        }
        for (const std::unique_ptr<UrbSlot>& slot : slots_) {
            if (slot) slot->pending = false;
        }
    }

  private:
    int fd_ = -1;
    int32_t deviceId_ = 0;
    uint8_t epIn_ = 0;
    std::array<std::unique_ptr<UrbSlot>, kInFlightUrbs> slots_{};
};

} // namespace

std::unique_ptr<UsbTransport> makeLinuxUsbTransport(const int fd) {
    return std::make_unique<LinuxUsbTransport>(fd);
}

} // namespace dish_usb
