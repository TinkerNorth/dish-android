// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "codec_keys.h"

#include <gtest/gtest.h>

#include <map>
#include <string>
#include <string_view>
#include <vector>

using namespace dish_screen;

namespace {

using Keys = std::map<std::string, int32_t>;

Keys vendorKeysOf(const std::string_view decoder) {
    Keys keys;
    for (const VendorKey& key : VENDOR_KEYS) {
        if (isKnownTo(key, decoder)) keys.emplace(key.key, key.value);
    }
    return keys;
}

} // namespace

TEST(CodecKeys, EachChipMakersDecodersAreToldTheirOwnKeys) {
    const std::string hisi = "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-";
    const Keys amlogic = {{"vendor.low-latency.enable", 1}, {"vdec-lowlatency", 1}};
    const Keys mediatek = {{"vendor.mtk.vdec.low.latency.mode", 1},
                           {"vdec-lowlatency", 1},
                           {"vendor.mtk-codec2.low-latency-mode", 1},
                           {"vendor.mtk-codec2.game-mode", 1}};
    const Keys nvidia = {{"vendor.low-latency.enable", 1}};
    const Keys rockchip = {{"vendor.low-latency.enable", 1}};
    const Keys qualcomm = {{"vendor.qti-ext-dec-low-latency.enable", 1},
                           {"vendor.qti-ext-dec-picture-order.enable", 1}};
    const Keys exynos = {{"vendor.rtc-ext-dec-low-latency.enable", 1}};
    const Keys hisilicon = {{hisi + "req", 1}, {hisi + "rdy", -1}};
    EXPECT_EQ(vendorKeysOf("OMX.amlogic.avc.decoder.awesome"), amlogic);
    EXPECT_EQ(vendorKeysOf("OMX.amlogic.hevc.decoder.awesome"), amlogic);
    EXPECT_EQ(vendorKeysOf("c2.amlogic.avc.decoder"), amlogic);
    EXPECT_EQ(vendorKeysOf("c2.amlogic.av1.decoder"), amlogic);
    EXPECT_EQ(vendorKeysOf("c2.mtk.hevc.decoder"), mediatek);
    EXPECT_EQ(vendorKeysOf("OMX.Nvidia.h264.decode"), nvidia);
    EXPECT_EQ(vendorKeysOf("c2.nvidia.hevc.decoder"), nvidia);
    EXPECT_EQ(vendorKeysOf("c2.rk.hevc.decoder"), rockchip);
    EXPECT_EQ(vendorKeysOf("OMX.MTK.VIDEO.DECODER.HEVC"), (Keys{{"vdec-lowlatency", 1}}));
    EXPECT_EQ(vendorKeysOf("omx.mtk.video.decoder.hevc"), (Keys{{"vdec-lowlatency", 1}}));
    EXPECT_EQ(vendorKeysOf("OMX.hisi.video.decoder.hevc"), hisilicon);
    EXPECT_EQ(vendorKeysOf("c2.hisi.hevc.decoder"), hisilicon);
    EXPECT_EQ(vendorKeysOf("C2.HISI.AVC.DECODER"), hisilicon);
    EXPECT_EQ(vendorKeysOf("c2.qti.avc.decoder"), qualcomm);
    EXPECT_EQ(vendorKeysOf("C2.QTI.HEVC.DECODER"), qualcomm);
    EXPECT_EQ(vendorKeysOf("OMX.qcom.video.decoder.avc"), qualcomm);
    EXPECT_EQ(vendorKeysOf("c2.exynos.h264.decoder"), exynos);
    EXPECT_EQ(vendorKeysOf("omx.exynos.avc.dec"), exynos);
    EXPECT_EQ(vendorKeysOf("c2.sec.hevc.decoder"), exynos);
}

// These start with the key and then show nothing, which no later step of the start would notice.
TEST(CodecKeys, ADecoderReportedToStopOnAKeyIsNeverToldIt) {
    for (const char* name :
         {"c2.amlogic.hevc.decoder", "C2.AMLOGIC.HEVC.DECODER", "c2.realtek.video.hevc.decoder",
          "c2.realtek.video.avc.decoder", "OMX.realtek.video.decoder", "OMX.RTK.video.decoder",
          "omx.rtk.video.decoder", "c2.rtk.hevc.decoder", "C2.RTK.AVC.DECODER"}) {
        EXPECT_EQ(vendorKeysOf(name), Keys{}) << name;
        EXPECT_FALSE(takesLowLatency(name)) << name;
    }
    // It refuses to start with the platform's key, and would lose its own keys with it.
    EXPECT_FALSE(takesLowLatency("OMX.hisi.video.decoder.avc"));
    EXPECT_FALSE(takesLowLatency("c2.hisi.hevc.decoder"));
}

TEST(CodecKeys, EveryOtherDecoderIsToldThePlatformsKey) {
    for (const char* name :
         {"c2.amlogic.avc.decoder", "OMX.amlogic.hevc.decoder.awesome", "c2.mtk.avc.decoder",
          "OMX.MTK.VIDEO.DECODER.AVC", "c2.qti.hevc.decoder", "c2.exynos.hevc.decoder",
          "c2.android.avc.decoder", "OMX.google.h264.decoder", ""}) {
        EXPECT_TRUE(takesLowLatency(name)) << name;
    }
    EXPECT_EQ(vendorKeysOf("c2.android.avc.decoder"), Keys{});
}

TEST(CodecKeys, AndroidSevenHandsOnNoKeyThatBeginsWithVendor) {
    const auto stepsOf = [](const std::string_view name, const int api) {
        std::vector<Eagerness> steps;
        for (uint32_t step = 0; step < startsOf(name, api); ++step) {
            steps.push_back(eagernessAt(name, step, api));
        }
        return steps;
    };
    const std::vector<Eagerness> all = {Eagerness::VendorOperatingRate, Eagerness::Vendor,
                                        Eagerness::Platform, Eagerness::Plain};
    const std::vector<Eagerness> fewer = {Eagerness::PlatformOperatingRate, Eagerness::Platform,
                                          Eagerness::Plain};
    EXPECT_EQ(stepsOf("OMX.qcom.video.decoder.avc", 25), fewer);
    EXPECT_EQ(stepsOf("OMX.qcom.video.decoder.avc", 26), all);
    // MediaTek's and Amlogic's own key is read by their changes to Android, on any version.
    EXPECT_EQ(stepsOf("OMX.MTK.VIDEO.DECODER.AVC", 24), all);
    EXPECT_EQ(stepsOf("OMX.amlogic.avc.decoder.awesome", 24), all);
    EXPECT_FALSE(isGivenTo(VENDOR_KEYS[12], "OMX.amlogic.avc.decoder.awesome", 24));
    EXPECT_TRUE(isGivenTo(VENDOR_KEYS[13], "OMX.amlogic.avc.decoder.awesome", 24));
    EXPECT_EQ(stepsOf("OMX.google.h264.decoder", 24), fewer);
    EXPECT_EQ(stepsOf("OMX.google.h264.decoder", 36), fewer);
}

TEST(CodecKeys, DroppingOperatingRateKeepsLowLatencyAndVendorKeysWhilePlainDropsMaxInputSize) {
    const EagernessFlags vendorFast = flagsOf(Eagerness::VendorOperatingRate);
    EXPECT_TRUE(vendorFast.maxInputSize);
    EXPECT_TRUE(vendorFast.platformLowLatency);
    EXPECT_TRUE(vendorFast.operatingRate);
    EXPECT_TRUE(vendorFast.vendorKeys);

    const EagernessFlags vendor = flagsOf(Eagerness::Vendor);
    EXPECT_TRUE(vendor.maxInputSize);
    EXPECT_TRUE(vendor.platformLowLatency);
    EXPECT_FALSE(vendor.operatingRate);
    EXPECT_TRUE(vendor.vendorKeys);

    const EagernessFlags platformFast = flagsOf(Eagerness::PlatformOperatingRate);
    EXPECT_TRUE(platformFast.maxInputSize);
    EXPECT_TRUE(platformFast.platformLowLatency);
    EXPECT_TRUE(platformFast.operatingRate);
    EXPECT_FALSE(platformFast.vendorKeys);

    const EagernessFlags platform = flagsOf(Eagerness::Platform);
    EXPECT_TRUE(platform.maxInputSize);
    EXPECT_TRUE(platform.platformLowLatency);
    EXPECT_FALSE(platform.operatingRate);
    EXPECT_FALSE(platform.vendorKeys);

    const EagernessFlags plain = flagsOf(Eagerness::Plain);
    EXPECT_FALSE(plain.maxInputSize);
    EXPECT_FALSE(plain.platformLowLatency);
    EXPECT_FALSE(plain.operatingRate);
    EXPECT_FALSE(plain.vendorKeys);

    EXPECT_EQ(operatingRateFor(0), 0);
    EXPECT_EQ(operatingRateFor(-30), 0);
    EXPECT_EQ(operatingRateFor(60), MAX_OPERATING_RATE);
    EXPECT_EQ(operatingRateFor(120), MAX_OPERATING_RATE);
    EXPECT_EQ(operatingRateFor(240), MAX_OPERATING_RATE);
    EXPECT_EQ(MAX_OPERATING_RATE, 32767);
    EXPECT_EQ(COLOR_STANDARD_BT709, 1);
    EXPECT_EQ(COLOR_STANDARD_BT2020, 6);
    EXPECT_EQ(COLOR_RANGE_LIMITED, 2);
    EXPECT_EQ(COLOR_TRANSFER_SDR_VIDEO, 3);
    EXPECT_EQ(COLOR_TRANSFER_ST2084, 6);

    const ColorFormatKeys sdr = colorFormatFor(false, 35);
    EXPECT_EQ(sdr.standard, COLOR_STANDARD_BT709);
    EXPECT_EQ(sdr.range, COLOR_RANGE_LIMITED);
    EXPECT_EQ(sdr.transfer, COLOR_TRANSFER_SDR_VIDEO);
    EXPECT_EQ(sdr.dataSpace, DATA_SPACE_BT709);

    const ColorFormatKeys hdr = colorFormatFor(true, 24);
    EXPECT_EQ(hdr.standard, COLOR_STANDARD_BT2020);
    EXPECT_EQ(hdr.range, COLOR_RANGE_LIMITED);
    EXPECT_EQ(hdr.transfer, COLOR_TRANSFER_ST2084);
    EXPECT_EQ(hdr.dataSpace, DATA_SPACE_BT2020_PQ);
    EXPECT_EQ(DATA_SPACE_BT2020_PQ, 0x11C60000);

    // Pre-API 24 falls back safely to SDR BT.709 colorimetry.
    const ColorFormatKeys legacyHdr = colorFormatFor(true, 23);
    EXPECT_EQ(legacyHdr.standard, COLOR_STANDARD_BT709);
    EXPECT_EQ(legacyHdr.transfer, COLOR_TRANSFER_SDR_VIDEO);
    EXPECT_EQ(legacyHdr.dataSpace, DATA_SPACE_BT709);
}
