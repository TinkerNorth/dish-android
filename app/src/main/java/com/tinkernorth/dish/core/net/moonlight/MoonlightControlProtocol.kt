// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

// Wire constants for the Moonlight control stream (Wolf
// protocols/control-specs.adoc and protocols/input-data.adoc, cross-checked
// against Wolf src/moonlight-protocol/moonlight/control.hpp). All values are
// protocol constants and never localized.

// Encrypted control packet header type (control-specs.adoc): fixed 0x0001.
const val PACKET_TYPE_ENCRYPTED = 0x0001

// Decrypted control-message types (the first u16 LE of the plaintext).
// TERMINATION is 0x0109 in Wolf's control.hpp, the reference this port is read
// against; the GFE-era control-specs.adoc says 0x0100 and a host of that
// generation still sends it, so the decoder reads both.
const val CTRL_TERMINATION = 0x0109
const val CTRL_TERMINATION_LEGACY = 0x0100
const val CTRL_PERIODIC_PING = 0x0200
const val CTRL_INPUT_DATA = 0x0206
const val CTRL_REQUEST_RFI = 0x0301
const val CTRL_REQUEST_IDR = 0x0302
const val CTRL_FRAME_FEC_STATUS = 0x5502

// Host -> client events carried inside the control stream.
const val EVENT_RUMBLE_DATA = 0x010B
const val EVENT_HDR_MODE = 0x010E
const val EVENT_RUMBLE_TRIGGERS = 0x5500
const val EVENT_MOTION = 0x5501
const val EVENT_RGB_LED = 0x5502
const val EVENT_ADAPTIVE_TRIGGERS = 0x5503
const val EVENT_PLAYER_LEDS = 0x5504

// INPUT_DATA sub-types (input-data.adoc). The wrapper's input-type field is
// little-endian; these are the host-order values.
const val INPUT_KEY_DOWN = 0x00000003
const val INPUT_KEY_UP = 0x00000004
const val INPUT_MOUSE_MOVE_ABS = 0x00000005
const val INPUT_MOUSE_MOVE_REL = 0x00000007
const val INPUT_MOUSE_BUTTON_DOWN = 0x00000008
const val INPUT_MOUSE_BUTTON_UP = 0x00000009
const val INPUT_MOUSE_SCROLL = 0x0000000A
const val INPUT_CONTROLLER_MULTI = 0x0000000C
const val INPUT_UTF8_TEXT = 0x00000017
const val INPUT_TOUCH = 0x55000001
const val INPUT_PEN = 0x55000002
const val INPUT_MOUSE_HSCROLL = 0x55000003
const val INPUT_CONTROLLER_ARRIVAL = 0x55000004
const val INPUT_CONTROLLER_TOUCH = 0x55000005
const val INPUT_CONTROLLER_MOTION = 0x55000006
const val INPUT_CONTROLLER_BATTERY = 0x55000007

// Extra mouse button IDs (Wolf control.hpp).
const val MOUSE_BUTTON_X1 = 0x04
const val MOUSE_BUTTON_X2 = 0x05

// Encryption capability flags for x-ss-general.encryptionEnabled.
const val SS_ENC_CONTROL_V2 = 0x01
const val SS_ENC_VIDEO = 0x02
const val SS_ENC_AUDIO = 0x04

// Maximum UTF-8 payload bytes per Moonlight INPUT_UTF8_TEXT packet.
const val MOONLIGHT_MAX_UTF8_TEXT_BYTES = 32

// TOUCH_EVENT_TYPE (control.hpp), shared by the touchscreen, pen and
// controller-touch packets; the controller path uses DOWN/MOVE/UP only.
const val TOUCH_EVENT_DOWN = 0x01
const val TOUCH_EVENT_UP = 0x02
const val TOUCH_EVENT_MOVE = 0x03

// BATTERY_STATE (control.hpp), one byte on the wire.
const val BATTERY_STATE_UNKNOWN = 0x00
const val BATTERY_NOT_PRESENT = 0x01
const val BATTERY_DISCHARGING = 0x02
const val BATTERY_CHARGING = 0x03
const val BATTERY_NOT_CHARGING = 0x04
const val BATTERY_FULL = 0x05
const val BATTERY_PERCENTAGE_UNKNOWN = 0xFF

// MOUSE_BUTTON_DOWN/UP button ids (Wolf control.hpp MOUSE_BUTTON_*).
const val MOUSE_BUTTON_LEFT = 0x01
const val MOUSE_BUTTON_MIDDLE = 0x02
const val MOUSE_BUTTON_RIGHT = 0x03

// Graceful termination reason (Wolf control.hpp TERMINATE_REASON_GRACEFULL,
// big-endian on the wire).
const val TERMINATE_REASON_GRACEFUL = 0x80030023.toInt()

// Controller-type values for CONTROLLER_ARRIVAL (the emulated-device pick).
const val CONTROLLER_TYPE_UNKNOWN = 0x00
const val CONTROLLER_TYPE_XBOX = 0x01
const val CONTROLLER_TYPE_PS = 0x02
const val CONTROLLER_TYPE_NINTENDO = 0x03

// CONTROLLER_ARRIVAL capability bits.
const val CAP_ANALOG_TRIGGERS = 0x01
const val CAP_RUMBLE = 0x02
const val CAP_TRIGGER_RUMBLE = 0x04
const val CAP_TOUCHPAD = 0x08
const val CAP_ACCELEROMETER = 0x10
const val CAP_GYRO = 0x20
const val CAP_BATTERY = 0x40
const val CAP_RGB_LED = 0x80

// CONTROLLER_MULTI button flags (input-data.adoc). effective = flags | (flags2 << 16).
const val BTN_DPAD_UP = 0x0001
const val BTN_DPAD_DOWN = 0x0002
const val BTN_DPAD_LEFT = 0x0004
const val BTN_DPAD_RIGHT = 0x0008
const val BTN_START = 0x0010
const val BTN_BACK = 0x0020
const val BTN_LEFT_STICK = 0x0040
const val BTN_RIGHT_STICK = 0x0080
const val BTN_LEFT_BUTTON = 0x0100
const val BTN_RIGHT_BUTTON = 0x0200
const val BTN_HOME = 0x0400
const val BTN_A = 0x1000
const val BTN_B = 0x2000
const val BTN_X = 0x4000
const val BTN_Y = 0x8000
const val BTN_PADDLE1 = 0x010000
const val BTN_PADDLE2 = 0x020000
const val BTN_PADDLE3 = 0x040000
const val BTN_PADDLE4 = 0x080000
const val BTN_TOUCHPAD = 0x100000
const val BTN_MISC = 0x200000

// Fixed framing constants moonlight-common-c stamps into the CONTROLLER_MULTI
// packet, confirmed byte-for-byte against Wolf's input-data.adoc network
// fixture and testControl.cpp. They are not payload; the host ignores their
// meaning but expects these exact values.
const val MULTI_HEADER_B = 0x001A
const val MULTI_MID_B = 0x0014
const val MULTI_TAIL_A = 0x009C
const val MULTI_TAIL_B = 0x0055

// Motion event type (control-specs.adoc): the host asks the client to START
// sending this stream at the given rate.
const val MOTION_TYPE_ACCEL = 0x01
const val MOTION_TYPE_GYRO = 0x02
