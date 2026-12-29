// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// GameActivity native entry point and inline gamepad key/motion event filters.

#include <android/input.h>
#include <android/keycodes.h>
#include <android/looper.h>
#include <game-activity/GameActivity.h>
#include <game-activity/GameActivityEvents.h>
#include <game-activity/native_app_glue/android_native_app_glue.h>

#include <cstdint>

#include "bits.h"
#include "gamepad_input.h"
#include "jni_helpers.h"
#include "log_port.h"
#include "tracked_mutex.h"

namespace {

float axisCur(const GameActivityMotionEvent* const ev, const int axis) {
    if (ev->pointerCount == 0) return 0.f;
    return ev->pointers[0].axisValues[axis];
}

// Returning true consumes the event so it can't trigger incidental View focus navigation.
bool isGamepadSource(const int32_t source) {
    return dish_bits::hasAllBits(source, AINPUT_SOURCE_GAMEPAD) ||
           dish_bits::hasAllBits(source, AINPUT_SOURCE_JOYSTICK);
}

static_assert(gamepad::KEY_ACTION_DOWN == AKEY_EVENT_ACTION_DOWN &&
                  gamepad::KEY_ACTION_UP == AKEY_EVENT_ACTION_UP,
              "gamepad_input.h mirrors the NDK's key actions");
static_assert(gamepad::MOTION_ACTION_MOVE == AMOTION_EVENT_ACTION_MOVE &&
                  gamepad::MOTION_ACTION_CANCEL == AMOTION_EVENT_ACTION_CANCEL,
              "gamepad_input.h mirrors the NDK's motion actions");

bool gamepadKeyFilter(const GameActivityKeyEvent* const ev) {
    if (!isGamepadSource(ev->source)) return false;
    const ScopedThreadRole role(ThreadRole::UiInput);
    return dish_jni::slotTable().applyFrameworkKey(ev->deviceId, ev->keyCode, ev->action);
}

// Latest sample wins: historicals are intermediate states the next apply overwrites anyway.
gamepad::FrameworkAxes joystickSampleOf(const GameActivityMotionEvent* const ev) {
    return gamepad::FrameworkAxes{
        axisCur(ev, AMOTION_EVENT_AXIS_X),        axisCur(ev, AMOTION_EVENT_AXIS_Y),
        axisCur(ev, AMOTION_EVENT_AXIS_Z),        axisCur(ev, AMOTION_EVENT_AXIS_RZ),
        axisCur(ev, AMOTION_EVENT_AXIS_RX),       axisCur(ev, AMOTION_EVENT_AXIS_RY),
        axisCur(ev, AMOTION_EVENT_AXIS_HAT_X),    axisCur(ev, AMOTION_EVENT_AXIS_HAT_Y),
        axisCur(ev, AMOTION_EVENT_AXIS_LTRIGGER), axisCur(ev, AMOTION_EVENT_AXIS_RTRIGGER),
        axisCur(ev, AMOTION_EVENT_AXIS_BRAKE),    axisCur(ev, AMOTION_EVENT_AXIS_GAS),
    };
}

bool gamepadMotionFilter(const GameActivityMotionEvent* const ev) {
    const bool isJoystick = dish_bits::hasAllBits(ev->source, AINPUT_SOURCE_JOYSTICK);
    if (!isJoystick) return false;
    const int32_t action = dish_bits::maskedBits(ev->action, AMOTION_EVENT_ACTION_MASK);
    const ScopedThreadRole role(ThreadRole::UiInput);
    dish_jni::slotTable().applyFrameworkMotion(ev->deviceId, action, joystickSampleOf(ev));
    return true;
}

// GameActivity only fills AXIS_X/Y by default; opt-in to every axis the motion filter reads.
void enableGamepadAxes() {
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_Z);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RZ);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RX);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RY);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_LTRIGGER);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RTRIGGER);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_BRAKE);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_GAS);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_HAT_X);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_HAT_Y);
}

// Answers whether the loop should run again: a looper error or a destroy request ends it.
bool pumpLooperOnce(struct android_app* const app) {
    int events = 0;
    struct android_poll_source* source = nullptr;
    const int result = ALooper_pollOnce(-1, nullptr, &events, reinterpret_cast<void**>(&source));
    if (result == ALOOPER_POLL_ERROR) {
        dish_log::error("ALooper_pollOnce returned ALOOPER_POLL_ERROR");
        return false;
    }
    if (source != nullptr) source->process(source->app, source);
    return app->destroyRequested == 0;
}

// The filters consume every event inline on the input thread, so the buffers are only drained
// here; nothing reads them.
void drainInputBuffers(struct android_app* const app) {
    struct android_input_buffer* const ib = android_app_swap_input_buffers(app);
    if (ib == nullptr) return;
    if (ib->motionEventsCount > 0) android_app_clear_motion_events(ib);
    if (ib->keyEventsCount > 0) android_app_clear_key_events(ib);
}

} // namespace

void android_main(struct android_app* app) {
    dish_log::info("android_main started (filter-inline input mode)");
    enableGamepadAxes();
    app->keyEventFilter = gamepadKeyFilter;
    app->motionEventFilter = gamepadMotionFilter;

    while (app->destroyRequested == 0) {
        if (!pumpLooperOnce(app)) break;
        drainInputBuffers(app);
    }
    dish_log::info("android_main: destroy requested, exiting");
}
