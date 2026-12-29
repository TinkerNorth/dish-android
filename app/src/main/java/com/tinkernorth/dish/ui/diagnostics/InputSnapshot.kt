// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import androidx.annotation.StringRes
import com.tinkernorth.dish.R

private const val SEPARATOR = " · "
internal const val INPUT_SNAPSHOT_FIELDS = 27

/**
 * One frame of a device's wire-facing input state, mirroring the native
 * `gamepad::packDeviceState` 27-int layout.
 */
data class InputSnapshot(
    val buttons: Int = 0,
    val lt: Int = 0,
    val rt: Int = 0,
    val lx: Int = 0,
    val ly: Int = 0,
    val rx: Int = 0,
    val ry: Int = 0,
    val motionValid: Boolean = false,
    val gx: Int = 0,
    val gy: Int = 0,
    val gz: Int = 0,
    val ax: Int = 0,
    val ay: Int = 0,
    val az: Int = 0,
    val touchValid: Boolean = false,
    val f0Active: Boolean = false,
    val f0Id: Int = 0,
    val f0X: Int = 0,
    val f0Y: Int = 0,
    val f1Active: Boolean = false,
    val f1Id: Int = 0,
    val f1X: Int = 0,
    val f1Y: Int = 0,
    val click: Boolean = false,
    val extButtons: Int = 0,
    val rightClick: Boolean = false,
    val wheel: Int = 0,
) {
    fun leftSample(): StickSample = StickSample(lx / AXIS_SCALE, ly / AXIS_SCALE)

    fun rightSample(): StickSample = StickSample(rx / AXIS_SCALE, ry / AXIS_SCALE)

    companion object {
        const val AXIS_SCALE = 32768f
    }
}

fun inputSnapshotFromNative(fields: IntArray): InputSnapshot? {
    if (fields.size < INPUT_SNAPSHOT_FIELDS) return null
    return InputSnapshot(
        buttons = fields[0],
        lt = fields[1],
        rt = fields[2],
        lx = fields[3],
        ly = fields[4],
        rx = fields[5],
        ry = fields[6],
        motionValid = fields[7] != 0,
        gx = fields[8],
        gy = fields[9],
        gz = fields[10],
        ax = fields[11],
        ay = fields[12],
        az = fields[13],
        touchValid = fields[14] != 0,
        f0Active = fields[15] != 0,
        f0Id = fields[16],
        f0X = fields[17],
        f0Y = fields[18],
        f1Active = fields[19] != 0,
        f1Id = fields[20],
        f1X = fields[21],
        f1Y = fields[22],
        click = fields[23] != 0,
        extButtons = fields[24],
        rightClick = fields[25] != 0,
        wheel = fields[26],
    )
}

// Wire XUSB button bits (mirror of gamepad_input.h): what the snapshot's `buttons` mask means.
enum class WireButton(
    val bit: Int,
    @StringRes val label: Int,
) {
    DPAD_UP(0x0001, R.string.inspector_button_dpad_up),
    DPAD_DOWN(0x0002, R.string.inspector_button_dpad_down),
    DPAD_LEFT(0x0004, R.string.inspector_button_dpad_left),
    DPAD_RIGHT(0x0008, R.string.inspector_button_dpad_right),
    START(0x0010, R.string.inspector_button_start),
    BACK(0x0020, R.string.inspector_button_back),
    THUMB_L(0x0040, R.string.inspector_button_left_stick),
    THUMB_R(0x0080, R.string.inspector_button_right_stick),
    LB(0x0100, R.string.inspector_button_lb),
    RB(0x0200, R.string.inspector_button_rb),
    GUIDE(0x0400, R.string.inspector_button_guide),
    A(0x1000, R.string.inspector_button_a),
    B(0x2000, R.string.inspector_button_b),
    X(0x4000, R.string.inspector_button_x),
    Y(0x8000, R.string.inspector_button_y),
}

// Protocol 4 extended-button bits (mirror of dish_wire::EXT_BUTTON_* in wire_encoders.h): what the
// snapshot's `extButtons` word means.
enum class ExtendedButton(
    val bit: Int,
    @StringRes val label: Int,
) {
    RIGHT_PADDLE1(0x0001, R.string.inspector_ext_right_paddle_1),
    LEFT_PADDLE1(0x0002, R.string.inspector_ext_left_paddle_1),
    RIGHT_PADDLE2(0x0004, R.string.inspector_ext_right_paddle_2),
    LEFT_PADDLE2(0x0008, R.string.inspector_ext_left_paddle_2),
    MISC1(0x0010, R.string.inspector_ext_misc_1),
    LEFT_PAD_CLICK(0x0020, R.string.inspector_ext_left_pad_click),
    RIGHT_PAD_CLICK(0x0040, R.string.inspector_ext_right_pad_click),
    LEFT_TRIGGER_CLICK(0x0080, R.string.inspector_ext_left_trigger_click),
    RIGHT_TRIGGER_CLICK(0x0100, R.string.inspector_ext_right_trigger_click),
    LEFT_STICK_TOUCH(0x0200, R.string.inspector_ext_left_stick_touch),
    RIGHT_STICK_TOUCH(0x0400, R.string.inspector_ext_right_stick_touch),
    LEFT_GRIP_TOUCH(0x0800, R.string.inspector_ext_left_grip_touch),
    RIGHT_GRIP_TOUCH(0x1000, R.string.inspector_ext_right_grip_touch),
}

internal fun Context.pressedText(snapshot: InputSnapshot): String {
    val wire = WireButton.entries.filter { (snapshot.buttons and it.bit) != 0 }.map { getString(it.label) }
    val extended = ExtendedButton.entries.filter { (snapshot.extButtons and it.bit) != 0 }.map { getString(it.label) }
    val pressed = (wire + extended).joinToString(SEPARATOR)
    return getString(R.string.inspector_pressed, pressed.ifEmpty { getString(R.string.inspector_none) })
}

internal fun Context.touchHintText(snapshot: InputSnapshot): String {
    if (!snapshot.touchValid) return getString(R.string.inspector_touch_missing)
    val pointerExtras =
        buildList {
            if (snapshot.rightClick) add(getString(R.string.inspector_right_click))
            if (snapshot.wheel != 0) add(getString(R.string.inspector_wheel, snapshot.wheel))
        }
    return pointerExtras.joinToString(SEPARATOR)
}
