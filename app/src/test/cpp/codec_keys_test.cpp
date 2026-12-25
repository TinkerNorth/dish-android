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
    const Keys mediatek = {{"vendor.mtk-codec2.low-latency-mode", 1},
                           {"vendor.mtk-codec2.game-mode", 1}};
    const Keys qualcomm = {{"vendor.qti-ext-dec-low-latency.enable", 1},
                           {"vendor.qti-ext-dec-picture-order.enable", 1}};
    const Keys exynos = {{"vendor.rtc-ext-dec-low-latency.enable", 1}};
    const Keys hisilicon = {{hisi + "req", 1}, {hisi + "rdy", -1}};
    EXPECT_EQ(vendorKeysOf("OMX.amlogic.avc.decoder.awesome"), amlogic);
    EXPECT_EQ(vendorKeysOf("OMX.amlogic.hevc.decoder.awesome"), amlogic);
    EXPECT_EQ(vendorKeysOf("c2.mtk.hevc.decoder"), mediatek);
    EXPECT_EQ(vendorKeysOf("OMX.MTK.VIDEO.DECODER.HEVC"), (Keys{{"vdec-lowlatency", 1}}));
    EXPECT_EQ(vendorKeysOf("OMX.hisi.video.decoder.hevc"), hisilicon);
    EXPECT_EQ(vendorKeysOf("c2.qti.avc.decoder"), qualcomm);
    EXPECT_EQ(vendorKeysOf("OMX.qcom.video.decoder.avc"), qualcomm);
    EXPECT_EQ(vendorKeysOf("c2.exynos.h264.decoder"), exynos);
}

// These start with the key and then show nothing, which no later step of the start would notice.
TEST(CodecKeys, ADecoderReportedToStopOnAKeyIsNeverToldIt) {
    for (const char* name : {"c2.amlogic.hevc.decoder", "c2.realtek.video.hevc.decoder",
                             "c2.realtek.video.avc.decoder", "OMX.realtek.video.decoder"}) {
        EXPECT_EQ(vendorKeysOf(name), Keys{}) << name;
        EXPECT_FALSE(takesLowLatency(name)) << name;
    }
    // It refuses to start with the platform's key, and would lose its own keys with it.
    EXPECT_FALSE(takesLowLatency("OMX.hisi.video.decoder.avc"));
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
    const std::vector<Eagerness> all = {Eagerness::Vendor, Eagerness::Platform, Eagerness::Plain};
    const std::vector<Eagerness> fewer = {Eagerness::Platform, Eagerness::Plain};
    EXPECT_EQ(stepsOf("OMX.qcom.video.decoder.avc", 25), fewer);
    EXPECT_EQ(stepsOf("OMX.qcom.video.decoder.avc", 26), all);
    // MediaTek's and Amlogic's own key is read by their changes to Android, on any version.
    EXPECT_EQ(stepsOf("OMX.MTK.VIDEO.DECODER.AVC", 24), all);
    EXPECT_EQ(stepsOf("OMX.amlogic.avc.decoder.awesome", 24), all);
    EXPECT_FALSE(isGivenTo(VENDOR_KEYS[9], "OMX.amlogic.avc.decoder.awesome", 24));
    EXPECT_TRUE(isGivenTo(VENDOR_KEYS[10], "OMX.amlogic.avc.decoder.awesome", 24));
    EXPECT_EQ(stepsOf("OMX.google.h264.decoder", 24), fewer);
    EXPECT_EQ(stepsOf("OMX.google.h264.decoder", 36), fewer);
}
