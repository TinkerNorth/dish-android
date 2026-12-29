// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Android USB-direct & Steam BLE device host: owns the claimed device registry, UsbPoller thread
// lifecycle over UsbTransportLinux, and feedback posting onto each pad's OutputWorker.

#include "usb_host.h"

#include <time.h>

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>

#include "dispatch.h"
#include "gamepad_input.h"
#include "hotpath_latency.h"
#include "log_port.h"
#include "thread_priority.h"
#include "tracked_mutex.h"
#include "usb_device_table.h"
#include "usb_parser_io.h"
#include "usb_parsers.h"
#include "usb_report_pipeline.h"
#include "usb_transport.h"
#include "usb_transport_linux.h"

namespace usbhost {

namespace {

constexpr int kUrbPollTimeoutMs = 100;

int64_t monotonicNowNs(void*) {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000LL + ts.tv_nsec;
}

void markInputReadLive(void*, const int32_t deviceId) { hotpath::markInputRead(deviceId); }

void applyUsbReportLive(void*, const int32_t deviceId, const gamepad::DeviceState& nu) {
    dispatch::applyUsbReport(deviceId, nu);
}

void applyUsbFrameLive(void*, const int32_t deviceId, const dish_slots::UsbFrame& frame) {
    dispatch::applyUsbFrame(deviceId, frame);
}

void applyPadMicMuteLive(void*, const int32_t deviceId, const bool muted) {
    dispatch::applyPadMicMute(deviceId, muted);
}

constexpr dish_usb::ReportPipelineCallbacks kLiveCallbacks{
    &markInputReadLive,   &applyUsbReportLive, &applyUsbFrameLive,
    &applyPadMicMuteLive, &monotonicNowNs,     nullptr,
};

bool writeBleLive(void*, const int32_t padId, const uint8_t target, const uint8_t* const bytes,
                  const size_t len) {
    return dispatch::writeBlePad(padId, target, bytes, len);
}

struct DeviceCtx final : public dish_usb::ReportSink {
    int32_t syntheticDeviceId = 0;
    uint16_t vid = 0;
    uint16_t pid = 0;
    uint8_t epIn = 0;
    uint16_t epInMaxPacket = 64;
    uint8_t epOut = 0;
    int interfaceNumber = 0;
    usbparsers::Parser parser = usbparsers::Parser::NONE;
    usbparsers::InitKind init = usbparsers::InitKind::NONE;
    std::string modelName;
    std::string parserName;
    usbparsers::Ds5FirmwareInfo firmware;
    bool unplugged = false;

    std::unique_ptr<dish_usb::UsbTransport> transport;
    dish_usb::UsbReportPipeline pipeline;
    dish_usb::UsbOutputAdapter output;
    dish_usb::BleOutputAdapter bleOutput;
    dish_usb::UsbDevice* entry = nullptr;

    std::atomic<bool> stop{false};
    std::thread poller;

    uint8_t bleReportId = 0;
    gamepad::DeviceState bleScratch{};

    void report(const uint8_t* const value, const size_t len) override {
        pipeline.publishBleNotification(bleReportId, value, len, bleScratch, kLiveCallbacks);
    }
};

dish_usb::UsbDeviceTable g_usbDevices;
TrackedMutex g_mtx{"usb.devices"};
std::unordered_map<int32_t, std::shared_ptr<DeviceCtx>> g_devices;
std::atomic<int32_t> g_nextSyntheticId{-1000};

int32_t allocSyntheticId() { return g_nextSyntheticId.fetch_sub(1, std::memory_order_relaxed); }

void keepIfCapturing(DeviceCtx& ctx, const uint8_t* const report, const size_t len) {
    dish_usb::ReportCapture& capture = ctx.entry->capture;
    if (!capture.armed()) return;
    capture.offer(report, len, dish_usb::outputClockMs());
}

bool reapReadyUrbs(DeviceCtx& ctx, gamepad::DeviceState& scratch) {
    while (true) {
        const dish_usb::ReapedUrb urb = ctx.transport->reapRead();
        if (urb.status == dish_usb::UrbStatus::Again) return true;
        if (urb.status == dish_usb::UrbStatus::Disconnected) {
            ctx.unplugged = true;
            return false;
        }
        if (urb.status == dish_usb::UrbStatus::Error) {
            dish_usb::bump(ctx.entry->stats.urbErrorCount);
            return false;
        }
        if (urb.rawStatus != 0) {
            dish_usb::bump(ctx.entry->stats.urbErrorCount);
            ctx.entry->stats.lastUrbStatus.store(urb.rawStatus, std::memory_order_relaxed);
        }
        if (urb.rawStatus == 0 && urb.length > 0 && urb.data != nullptr) {
            ctx.pipeline.publishReport(urb.data, urb.length, scratch, kLiveCallbacks);
            keepIfCapturing(ctx, urb.data, urb.length);
        }
        if (!ctx.transport->resubmitRead(urb.slotIndex)) {
            dish_usb::bump(ctx.entry->stats.urbErrorCount);
            return false;
        }
    }
}

void pollLoop(const std::shared_ptr<DeviceCtx>& ctx) {
    const ScopedThreadRole role(ThreadRole::UsbPoller);
    dish::elevateCurrentThreadToInputPriority();
    const int submitted = ctx->transport->startReadRing(ctx->epIn, ctx->epInMaxPacket);
    if (submitted == 0) {
        dish_log::error("dev=%d initial submit failed, exiting poll loop", ctx->syntheticDeviceId);
        return;
    }

    gamepad::DeviceState scratch{};
    bool running = true;
    while (running && !ctx->stop.load(std::memory_order_relaxed)) {
        const dish_usb::PollOutcome outcome =
            ctx->transport->waitForRead(kUrbPollTimeoutMs, ctx->stop);
        if (outcome == dish_usb::PollOutcome::Stop) break;
        if (outcome == dish_usb::PollOutcome::Idle) continue;
        running = reapReadyUrbs(*ctx, scratch);
    }

    ctx->transport->discardAndDrainReads();
    dish_log::info("dev=%d poll loop exited", ctx->syntheticDeviceId);
}

void shutdownDevice(const std::shared_ptr<DeviceCtx>& ctx) {
    ctx->stop.store(true, std::memory_order_relaxed);
    if (ctx->poller.joinable()) ctx->poller.join();
    ctx->entry->output.stop();
    const bool restorable =
        !ctx->unplugged &&
        usbparsers::controllerIsThere(ctx->pipeline.receiverSlot, ctx->pipeline.linked);
    if (restorable && ctx->transport) {
        usbparsers::runTeardown(*ctx->transport, ctx->interfaceNumber, ctx->parser);
    }
    if (ctx->transport) {
        ctx->transport->releaseAndReattach(ctx->interfaceNumber);
        ctx->transport->close();
    }
}

struct AttachTarget {
    std::unique_ptr<dish_usb::UsbTransport> transport;
    uint16_t vid = 0;
    uint16_t pid = 0;
    int interfaceNumber = -1;
    uint8_t epIn = 0;
    uint16_t epInMaxPacket = 0;
    uint8_t epOut = 0;
    usbparsers::Classification classification;
    std::string modelName;
};

void giveBack(AttachTarget& t, const bool receiverSlot) {
    if (!t.transport) return;
    if (!receiverSlot) {
        usbparsers::runTeardown(*t.transport, t.interfaceNumber, t.classification.parser);
    }
    t.transport->releaseAndReattach(t.interfaceNumber);
    t.transport->close();
}

struct PadReady {
    bool ok = false;
    int64_t initSentMs = usbparsers::NEVER_SENT_MS;
    usbparsers::WriteVerdict initVerdict;
};

PadReady readyPad(AttachTarget& t) {
    const usbparsers::Parser parser = t.classification.parser;
    usbparsers::WriteVerdict initVerdict;
    const bool initialised =
        usbparsers::runInit(*t.transport, t.interfaceNumber, t.epOut, t.classification.init,
                            dish_usb::outputClockMs(), initVerdict);
    if (!initialised) {
        dish_log::info("attach %04X:%04X (%s): init failed, falling back to routed", t.vid, t.pid,
                       t.modelName.c_str());
        giveBack(t, false);
        return PadReady{};
    }
    const int64_t initSentMs = dish_usb::outputClockMs();
    const bool startsBySwitchMachine =
        t.classification.init == usbparsers::InitKind::SWITCH_PRO_HANDSHAKE;
    const usbparsers::ProbeOutcome probed =
        startsBySwitchMachine
            ? dish_usb::startSwitchPad(*t.transport, t.epIn, t.epInMaxPacket, t.epOut, parser,
                                       initVerdict)
            : dish_usb::probeEndpoint(*t.transport, t.epIn, t.epInMaxPacket, parser);
    if (!usbparsers::probePermitsClaim(probed, usbparsers::isVerifiedFastLane(t.vid, t.pid),
                                       parser)) {
        dish_log::info(
            "attach %04X:%04X (%s): %s, releasing to framework", t.vid, t.pid, t.modelName.c_str(),
            probed == usbparsers::ProbeOutcome::SILENT ? "no reports" : "reports did not decode");
        giveBack(t, false);
        return PadReady{};
    }
    if (probed == usbparsers::ProbeOutcome::SILENT) {
        dish_log::info("attach %04X:%04X (%s): silent at rest, claiming verified model", t.vid,
                       t.pid, t.modelName.c_str());
    }
    return PadReady{true, initSentMs, initVerdict};
}

void readModelFeatures(AttachTarget& t, DeviceCtx& ctx) {
    const usbparsers::Parser parser = t.classification.parser;
    ctx.pipeline.stickRange.productId = t.pid;
    if (parser == usbparsers::Parser::GENERIC_HID_GAMEPAD) {
        usbparsers::fetchHidLayout(*ctx.transport, t.interfaceNumber,
                                   ctx.pipeline.stickRange.hidLayout);
        ctx.pipeline.stickRange.hidLayout.order = t.classification.order;
    } else if (parser == usbparsers::Parser::DUALSHOCK4) {
        usbparsers::fetchPsCalibration(*ctx.transport, t.interfaceNumber, 0x02,
                                       ctx.pipeline.stickRange.psImu);
    } else if (parser == usbparsers::Parser::DUALSENSE) {
        usbparsers::fetchPsCalibration(*ctx.transport, t.interfaceNumber, 0x05,
                                       ctx.pipeline.stickRange.psImu);
        usbparsers::fetchDs5FirmwareInfo(*ctx.transport, t.interfaceNumber, ctx.firmware);
        ctx.output.feedback.ds5VibrationV2 = usbparsers::ds5UsesVibrationV2(t.pid, ctx.firmware);
        dish_log::info("attach %04X:%04X: DualSense feature version %04X (%s), rumble mode %s",
                       t.vid, t.pid, ctx.firmware.featureVersion,
                       ctx.firmware.valid ? "read" : "unread",
                       ctx.output.feedback.ds5VibrationV2 ? "v2" : "v1");
    }
}

AttachResult startDevice(AttachTarget& t, const bool receiverSlot, const int64_t settingsSentMs,
                         const usbparsers::WriteVerdict& initVerdict) {
    AttachResult out;
    auto ctx = std::make_shared<DeviceCtx>();
    ctx->syntheticDeviceId = allocSyntheticId();
    ctx->entry = g_usbDevices.claim(ctx->syntheticDeviceId);
    if (ctx->entry == nullptr) {
        dish_log::error("attach %04X:%04X (%s): %u pads already claimed, releasing to framework",
                        t.vid, t.pid, t.modelName.c_str(),
                        static_cast<unsigned>(dish_usb::MAX_USB_DEVICES));
        giveBack(t, receiverSlot);
        return out;
    }
    ctx->transport = std::move(t.transport);
    ctx->transport->setLogDeviceId(ctx->syntheticDeviceId);
    ctx->vid = t.vid;
    ctx->pid = t.pid;
    ctx->epIn = t.epIn;
    ctx->epInMaxPacket = t.epInMaxPacket == 0 ? 64 : t.epInMaxPacket;
    ctx->epOut = t.epOut;
    ctx->interfaceNumber = t.interfaceNumber;
    ctx->parser = t.classification.parser;
    ctx->init = t.classification.init;
    ctx->modelName = t.modelName;
    ctx->parserName = usbparsers::parserName(t.classification.parser);

    ctx->pipeline.deviceId = ctx->syntheticDeviceId;
    ctx->pipeline.parser = ctx->parser;
    ctx->pipeline.entry = ctx->entry;
    readModelFeatures(t, *ctx);
    if (receiverSlot) {
        ctx->pipeline.receiverSlot = true;
        ctx->pipeline.markLinked(false);
        ctx->output.feedback.controllerAway = true;
    }

    {
        const std::lock_guard<TrackedMutex> lock(g_mtx);
        g_devices[ctx->syntheticDeviceId] = ctx;
    }
    dispatch::prewarmDevice(ctx->syntheticDeviceId);

    ctx->output.transport = ctx->transport.get();
    ctx->output.interfaceNumber = t.interfaceNumber;
    ctx->output.epOut = t.epOut;
    ctx->output.parser = ctx->parser;
    ctx->output.init = ctx->init;
    ctx->output.feedback.settingsSentMs = settingsSentMs;
    ctx->output.verdicts = &ctx->entry->stats.lastWrite;
    if (initVerdict.recorded) ctx->entry->stats.lastWrite.post(initVerdict);
    ctx->entry->output.start(ctx->syntheticDeviceId, ctx->output);
    ctx->poller = std::thread(pollLoop, ctx);

    dish_log::info("attach ok: %04X:%04X (%s) dev=%d parser=%s ep=0x%02X max=%u%s", t.vid, t.pid,
                   t.modelName.c_str(), ctx->syntheticDeviceId, ctx->parserName.c_str(), ctx->epIn,
                   static_cast<unsigned>(ctx->epInMaxPacket),
                   receiverSlot ? " (receiver slot)" : "");
    out.syntheticDeviceId = ctx->syntheticDeviceId;
    out.ok = true;
    return out;
}

std::shared_ptr<DeviceCtx> findDevice(const int32_t deviceId) {
    const std::lock_guard<TrackedMutex> lock(g_mtx);
    const auto it = g_devices.find(deviceId);
    return it == g_devices.end() ? nullptr : it->second;
}

std::shared_ptr<DeviceCtx> takeDevice(const int32_t deviceId) {
    const std::lock_guard<TrackedMutex> lock(g_mtx);
    const auto it = g_devices.find(deviceId);
    if (it == g_devices.end()) return nullptr;
    std::shared_ptr<DeviceCtx> ctx = it->second;
    g_devices.erase(it);
    return ctx;
}

void finishDetach(const int32_t deviceId, const DeviceCtx& ctx) {
    g_usbDevices.release(deviceId);
    dispatch::resetAndPublish(deviceId);
    dispatch::forgetDevice(deviceId);
    hotpath::forgetDevice(deviceId);
    dish_log::info("detach dev=%d (%s) done", deviceId, ctx.modelName.c_str());
}

bool runBleConfig(const DeviceCtx& ctx, const usbparsers::SteamConfig stage) {
    usbparsers::BleWrite w;
    for (int i = 0; usbparsers::buildSteamBleConfigWrite(ctx.parser, stage, i, w); i++) {
        if (!dispatch::writeBlePad(ctx.syntheticDeviceId, w.target, w.bytes, w.len)) return false;
    }
    return true;
}

} // namespace

AttachResult attachDevice(const int fd, const uint16_t vid, const uint16_t pid,
                          const int interfaceNumber, const uint8_t epIn,
                          const uint16_t epInMaxPacket, const uint8_t epOut, const uint8_t ifClass,
                          const uint8_t ifSubclass, const uint8_t ifProtocol,
                          const bool receiverSlot) {
    const usbparsers::Classification classification =
        usbparsers::classifyDevice(vid, pid, ifClass, ifSubclass, ifProtocol);
    const std::string modelName =
        classification.name != nullptr ? classification.name : "USB controller";
    AttachTarget t{dish_usb::makeLinuxUsbTransport(fd),
                   vid,
                   pid,
                   interfaceNumber,
                   epIn,
                   epInMaxPacket,
                   epOut,
                   classification,
                   modelName};
    if (!t.transport->claimInterface(interfaceNumber)) {
        t.transport->releaseAndReattach(interfaceNumber);
        t.transport->close();
        return AttachResult{};
    }
    if (receiverSlot) {
        if (!usbparsers::runReceiverStateRequest(*t.transport, interfaceNumber,
                                                 classification.parser)) {
            dish_log::info("attach %04X:%04X (%s): slot %d not asked, first report says state", vid,
                           pid, modelName.c_str(), interfaceNumber);
        }
        return startDevice(t, true, usbparsers::NEVER_SENT_MS, usbparsers::WriteVerdict{});
    }
    const PadReady ready = readyPad(t);
    if (!ready.ok) return AttachResult{};
    return startDevice(t, false, ready.initSentMs, ready.initVerdict);
}

void detachDevice(const int32_t syntheticDeviceId) {
    const std::shared_ptr<DeviceCtx> ctx = takeDevice(syntheticDeviceId);
    if (!ctx) return;
    shutdownDevice(ctx);
    finishDetach(syntheticDeviceId, *ctx);
}

AttachResult attachBlePad(const uint16_t vid, const uint16_t pid, const uint8_t inputReportId) {
    const usbparsers::KnownDevice* const model = usbparsers::lookupBluetoothModel(vid, pid);
    if (model == nullptr) {
        dish_log::error("Bluetooth LE attach %04X:%04X: no Steam Controller identity", vid, pid);
        return AttachResult{};
    }
    auto ctx = std::make_shared<DeviceCtx>();
    ctx->syntheticDeviceId = allocSyntheticId();
    ctx->entry = g_usbDevices.claim(ctx->syntheticDeviceId);
    if (ctx->entry == nullptr) {
        dish_log::error("Bluetooth LE attach %04X:%04X: %u pads already claimed", vid, pid,
                        static_cast<unsigned>(dish_usb::MAX_USB_DEVICES));
        return AttachResult{};
    }
    ctx->vid = vid;
    ctx->pid = pid;
    ctx->parser = model->parser;
    ctx->init = model->init;
    ctx->modelName = model->name;
    ctx->parserName = usbparsers::parserName(model->parser);
    ctx->pipeline.deviceId = ctx->syntheticDeviceId;
    ctx->pipeline.parser = model->parser;
    ctx->pipeline.entry = ctx->entry;
    ctx->pipeline.stickRange.productId = pid;
    ctx->bleReportId = inputReportId;
    ctx->bleOutput.padId = ctx->syntheticDeviceId;
    ctx->bleOutput.parser = model->parser;
    ctx->bleOutput.writeBle = &writeBleLive;
    {
        const std::lock_guard<TrackedMutex> lock(g_mtx);
        g_devices[ctx->syntheticDeviceId] = ctx;
    }
    dispatch::prewarmDevice(ctx->syntheticDeviceId);
    dish_log::info("Bluetooth LE attach: %04X:%04X (%s) dev=%d parser=%s report=0x%02X", vid, pid,
                   ctx->modelName.c_str(), ctx->syntheticDeviceId, ctx->parserName.c_str(),
                   inputReportId);
    return AttachResult{ctx->syntheticDeviceId, true};
}

bool startBlePad(const int32_t padId) {
    const std::shared_ptr<DeviceCtx> ctx = findDevice(padId);
    if (!ctx) return false;
    if (!runBleConfig(*ctx, usbparsers::SteamConfig::QUIET)) {
        dish_log::info("dev=%d (%s): a Bluetooth LE quiet write was refused", padId,
                       ctx->modelName.c_str());
        return false;
    }
    ctx->bleOutput.feedback.settingsSentMs = dish_usb::outputClockMs();
    ctx->entry->reports.store(ctx.get(), std::memory_order_release);
    ctx->entry->output.start(padId, ctx->bleOutput);
    return true;
}

void deliverBleReport(const int32_t padId, const uint8_t* const value, const size_t len) {
    g_usbDevices.deliver(padId, value, len);
}

void detachBlePad(const int32_t padId, const bool restore) {
    const std::shared_ptr<DeviceCtx> ctx = takeDevice(padId);
    if (!ctx) return;
    g_usbDevices.retire(padId);
    ctx->entry->output.stop();
    const bool restored = !restore || runBleConfig(*ctx, usbparsers::SteamConfig::RESTORE);
    if (!restored) {
        dish_log::info("dev=%d (%s): a Bluetooth LE restore write was refused", padId,
                       ctx->modelName.c_str());
    }
    finishDetach(padId, *ctx);
}

uint64_t getUrbCount(const int32_t deviceId) {
    return g_usbDevices.read<uint64_t>(deviceId, 0, [](const dish_usb::UsbDeviceStats& s) {
        return s.urbCount.load(std::memory_order_relaxed);
    });
}

uint64_t getMotionCount(const int32_t deviceId) {
    return g_usbDevices.read<uint64_t>(deviceId, 0, [](const dish_usb::UsbDeviceStats& s) {
        return s.motionCount.load(std::memory_order_relaxed);
    });
}

uint64_t getUrbErrorCount(const int32_t deviceId) {
    return g_usbDevices.read<uint64_t>(deviceId, 0, [](const dish_usb::UsbDeviceStats& s) {
        return s.urbErrorCount.load(std::memory_order_relaxed);
    });
}

bool isPadLinked(const int32_t deviceId) {
    return g_usbDevices.read<bool>(deviceId, false, [](const dish_usb::UsbDeviceStats& s) {
        return s.linked.load(std::memory_order_relaxed);
    });
}

bool isClaimedDevice(const int32_t deviceId) {
    return g_usbDevices.read<bool>(deviceId, false,
                                   [](const dish_usb::UsbDeviceStats&) { return true; });
}

int32_t getPadBattery(const int32_t deviceId) {
    return g_usbDevices.read<int32_t>(deviceId, -1, [](const dish_usb::UsbDeviceStats& s) {
        return s.lastBattery.load(std::memory_order_relaxed);
    });
}

std::string deviceInfoJson(const int32_t deviceId) {
    const std::shared_ptr<DeviceCtx> ctx = findDevice(deviceId);
    if (!ctx) return "";
    dish_usb::DeviceInfoSummary info;
    info.modelName = ctx->modelName;
    info.parserName = ctx->parserName;
    info.init = ctx->init;
    info.epInMaxPacket = ctx->epInMaxPacket;
    info.epOut = ctx->epOut;
    info.lastUrbStatus =
        g_usbDevices.read<int32_t>(deviceId, 0, [](const dish_usb::UsbDeviceStats& s) {
            return s.lastUrbStatus.load(std::memory_order_relaxed);
        });
    info.firmware = ctx->firmware;
    return dish_usb::formatDeviceInfoJson(info);
}

LastWrite lastWrite(const int32_t deviceId) {
    const usbparsers::WriteVerdict v = g_usbDevices.lastWrite(deviceId);
    LastWrite out;
    out.verdict = v;
    out.ageMs = v.recorded ? dish_usb::outputClockMs() - v.atMs : 0;
    return out;
}

bool armReportCapture(const int32_t deviceId) { return g_usbDevices.armCapture(deviceId); }

std::string capturedReportsJson(const int32_t deviceId) {
    dish_usb::CapturedReport reports[dish_usb::CAPTURE_REPORTS];
    const size_t n = g_usbDevices.capturedReports(deviceId, reports, dish_usb::CAPTURE_REPORTS);
    return dish_usb::formatCapturedReportsJson(reports, n, dish_usb::outputClockMs());
}

void sendRumble(const int32_t syntheticDeviceId, const uint16_t strong, const uint16_t weak,
                const uint16_t durationMs) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postRumble(syntheticDeviceId, strong, weak, durationMs);
    });
}

void sendTriggerRumble(const int32_t syntheticDeviceId, const uint16_t left, const uint16_t right,
                       const uint16_t durationMs) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postTriggerRumble(syntheticDeviceId, left, right, durationMs);
    });
}

void sendLightbar(const int32_t syntheticDeviceId, const uint8_t r, const uint8_t g,
                  const uint8_t b) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postLightbar(syntheticDeviceId, r, g, b);
    });
}

void sendPlayerLeds(const int32_t syntheticDeviceId, const uint8_t ledMask) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postPlayerLeds(syntheticDeviceId, ledMask);
    });
}

void sendTriggerEffects(const int32_t syntheticDeviceId, const uint8_t* const left,
                        const uint8_t* const right) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postTriggerEffects(syntheticDeviceId, left, right);
    });
}

void sendMicMuteLed(const int32_t syntheticDeviceId, const uint8_t state) {
    g_usbDevices.post(syntheticDeviceId, [&](dish_usb::OutputWorker& output) {
        output.postMicLed(syntheticDeviceId, state);
    });
}

void setTrackpadPick(const int32_t syntheticDeviceId, const gamepad::TrackpadPick pick) {
    const std::shared_ptr<DeviceCtx> ctx = findDevice(syntheticDeviceId);
    if (!ctx) return;
    ctx->pipeline.trackpadPick.store(static_cast<uint8_t>(pick), std::memory_order_relaxed);
}

} // namespace usbhost
