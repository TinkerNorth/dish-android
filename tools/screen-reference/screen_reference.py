#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""Reference for the media lane of docs/contract.md, "Screen, sound and apps".

Plain Python, standard library only, written for reading rather than speed. It is
the second, independent computation of the lane's bytes: the implementations in
Satellite and in the clients test against the vectors this file writes, so two
implementations that pass agree byte for byte.

It writes two renderings of the same vectors into one directory: screen-v1.json
for anything that reads JSON, and screen_vectors.h for C++ tests that have no
JSON parser. A client repository carries a byte-identical copy of this file and
of both vector files.

    python3 -I tools/screen-reference/screen_reference.py --selftest
    python3 -I tools/screen-reference/screen_reference.py --write [--dir DIR]
    python3 -I tools/screen-reference/screen_reference.py --check [--dir DIR]

DIR defaults to tests/fixtures/screen-vectors under the repository root.
"""

import hashlib
import hmac
import json
import pathlib
import struct
import sys

DEFAULT_DIR = pathlib.Path(__file__).resolve().parents[2] / "tests" / "fixtures" / "screen-vectors"
JSON_NAME = "screen-v1.json"
HEADER_NAME = "screen_vectors.h"

DIR_UP = 0x00
DIR_DOWN = 0x01
MEDIA_INFO = b"satellite-media-v1"
VIEWER_TAG_LABEL = b"satellite-viewer-tag"

KIND_VIDEO = 0x01
KIND_AUDIO = 0x02
KIND_PROBE = 0x03
KIND_PONG = 0x04
KIND_IDLE = 0x05
KIND_END = 0x06
KIND_PING = 0x81
KIND_REPORT = 0x82
KIND_PROBE_ACK = 0x83

VIDEO_KEYFRAME = 0x01
VIDEO_REPAIR = 0x02
AUDIO_REDUNDANT = 0x01
REPORT_GAP = 0x01
REPORT_NEED_KEYFRAME = 0x02
REPORT_BEHIND = 0x04
NOTHING_TO_ECHO = 0xFFFF

CLEAR_HEADER_BYTES = 12
PROBE_TOKEN_BYTES = 8
TAG_BYTES = 16
VIDEO_HEADER_BYTES = 32
VIDEO_OVERHEAD_BYTES = CLEAR_HEADER_BYTES + VIDEO_HEADER_BYTES + TAG_BYTES
SHARD_LIMIT_START = 1200 - VIDEO_OVERHEAD_BYTES
SHARD_LIMIT_PROBED = 1472 - VIDEO_OVERHEAD_BYTES
MAX_DATA_SHARDS = 4096
MAX_BLOCK_DATA_SHARDS = 128
REPLAY_WINDOW = 16384


# ---------------------------------------------------------------- HKDF (RFC 5869)

def hkdf_sha256_32(ikm, salt, info):
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    return hmac.new(prk, info + b"\x01", hashlib.sha256).digest()


def media_key(pairing_key, stream_salt, viewer_salt, stream_id, direction):
    info = MEDIA_INFO + bytes([direction]) + struct.pack(">I", stream_id)
    return hkdf_sha256_32(pairing_key, stream_salt + viewer_salt, info)


def viewer_tag(viewer_salt):
    return hashlib.sha256(VIEWER_TAG_LABEL + viewer_salt).digest()[:8]


# ------------------------------------------------- ChaCha20-Poly1305 (RFC 8439)

def _rotl32(value, count):
    return ((value << count) & 0xFFFFFFFF) | (value >> (32 - count))


def _quarter_round(state, a, b, c, d):
    state[a] = (state[a] + state[b]) & 0xFFFFFFFF
    state[d] = _rotl32(state[d] ^ state[a], 16)
    state[c] = (state[c] + state[d]) & 0xFFFFFFFF
    state[b] = _rotl32(state[b] ^ state[c], 12)
    state[a] = (state[a] + state[b]) & 0xFFFFFFFF
    state[d] = _rotl32(state[d] ^ state[a], 8)
    state[c] = (state[c] + state[d]) & 0xFFFFFFFF
    state[b] = _rotl32(state[b] ^ state[c], 7)


def _chacha20_block(key, counter, nonce):
    constants = (0x61707865, 0x3320646E, 0x79622D32, 0x6B206574)
    initial = list(constants) + list(struct.unpack("<8I", key)) + [counter] + list(struct.unpack("<3I", nonce))
    state = list(initial)
    for _ in range(10):
        _quarter_round(state, 0, 4, 8, 12)
        _quarter_round(state, 1, 5, 9, 13)
        _quarter_round(state, 2, 6, 10, 14)
        _quarter_round(state, 3, 7, 11, 15)
        _quarter_round(state, 0, 5, 10, 15)
        _quarter_round(state, 1, 6, 11, 12)
        _quarter_round(state, 2, 7, 8, 13)
        _quarter_round(state, 3, 4, 9, 14)
    return struct.pack("<16I", *((state[i] + initial[i]) & 0xFFFFFFFF for i in range(16)))


def _chacha20_xor(key, counter, nonce, data):
    out = bytearray()
    for offset in range(0, len(data), 64):
        block = _chacha20_block(key, counter + offset // 64, nonce)
        chunk = data[offset:offset + 64]
        out.extend(a ^ b for a, b in zip(chunk, block))
    return bytes(out)


def _poly1305(key, message):
    r = int.from_bytes(key[:16], "little") & 0x0FFFFFFC0FFFFFFC0FFFFFFC0FFFFFFF
    s = int.from_bytes(key[16:], "little")
    prime = (1 << 130) - 5
    accumulator = 0
    for offset in range(0, len(message), 16):
        chunk = message[offset:offset + 16]
        accumulator = ((accumulator + int.from_bytes(chunk + b"\x01", "little")) * r) % prime
    return ((accumulator + s) & ((1 << 128) - 1)).to_bytes(16, "little")


def _pad16(data):
    return b"\x00" * (-len(data) % 16)


def chacha20poly1305_seal(key, nonce, aad, plaintext):
    poly_key = _chacha20_block(key, 0, nonce)[:32]
    ciphertext = _chacha20_xor(key, 1, nonce, plaintext)
    mac_data = aad + _pad16(aad) + ciphertext + _pad16(ciphertext)
    mac_data += struct.pack("<QQ", len(aad), len(ciphertext))
    return ciphertext + _poly1305(poly_key, mac_data)


# ------------------------------------------------------ AES-256-GCM (SP 800-38D)

def _aes_tables():
    sbox = [0] * 256
    p = q = 1
    while True:
        p = p ^ ((p << 1) & 0xFF) ^ (0x1B if p & 0x80 else 0)
        q ^= q << 1
        q ^= q << 2
        q ^= q << 4
        q &= 0xFF
        if q & 0x80:
            q ^= 0x09
        x = q ^ _rotl8(q, 1) ^ _rotl8(q, 2) ^ _rotl8(q, 3) ^ _rotl8(q, 4)
        sbox[p] = x ^ 0x63
        if p == 1:
            break
    sbox[0] = 0x63
    return sbox


def _rotl8(value, count):
    return ((value << count) | (value >> (8 - count))) & 0xFF


_SBOX = _aes_tables()


def _xtime(value):
    return ((value << 1) ^ 0x1B) & 0xFF if value & 0x80 else value << 1


def _aes256_round_keys(key):
    words = [list(key[i:i + 4]) for i in range(0, 32, 4)]
    rcon = 1
    for i in range(8, 60):
        word = list(words[i - 1])
        if i % 8 == 0:
            word = [_SBOX[b] for b in word[1:] + word[:1]]
            word[0] ^= rcon
            rcon = _xtime(rcon)
        elif i % 8 == 4:
            word = [_SBOX[b] for b in word]
        words.append([a ^ b for a, b in zip(words[i - 8], word)])
    return [sum(words[r * 4:r * 4 + 4], []) for r in range(15)]


def _aes256_encrypt_block(round_keys, block):
    state = [a ^ b for a, b in zip(block, round_keys[0])]
    for round_index in range(1, 15):
        state = [_SBOX[b] for b in state]
        state = [state[(i + 4 * (i % 4)) % 16] for i in range(16)]
        if round_index != 14:
            mixed = []
            for column in range(4):
                a = state[column * 4:column * 4 + 4]
                total = a[0] ^ a[1] ^ a[2] ^ a[3]
                mixed.extend(a[i] ^ total ^ _xtime(a[i] ^ a[(i + 1) % 4]) for i in range(4))
            state = mixed
        state = [a ^ b for a, b in zip(state, round_keys[round_index])]
    return bytes(state)


def _ghash_multiply(x, y):
    z = 0
    v = y
    for bit in range(127, -1, -1):
        if (x >> bit) & 1:
            z ^= v
        v = (v >> 1) ^ (0xE1 << 120 if v & 1 else 0)
    return z


def _ghash(h, aad, ciphertext):
    data = aad + _pad16(aad) + ciphertext + _pad16(ciphertext)
    data += struct.pack(">QQ", len(aad) * 8, len(ciphertext) * 8)
    y = 0
    for offset in range(0, len(data), 16):
        y = _ghash_multiply(y ^ int.from_bytes(data[offset:offset + 16], "big"), h)
    return y


def aes256gcm_seal(key, nonce, aad, plaintext):
    round_keys = _aes256_round_keys(key)
    h = int.from_bytes(_aes256_encrypt_block(round_keys, bytes(16)), "big")
    ciphertext = bytearray()
    for offset in range(0, len(plaintext), 16):
        counter_block = nonce + struct.pack(">I", 2 + offset // 16)
        keystream = _aes256_encrypt_block(round_keys, counter_block)
        ciphertext.extend(a ^ b for a, b in zip(plaintext[offset:offset + 16], keystream))
    mask = int.from_bytes(_aes256_encrypt_block(round_keys, nonce + b"\x00\x00\x00\x01"), "big")
    tag = (_ghash(h, aad, bytes(ciphertext)) ^ mask).to_bytes(16, "big")
    return bytes(ciphertext) + tag


SEALERS = {"chacha20poly1305": chacha20poly1305_seal, "aes256gcm": aes256gcm_seal}


# -------------------------------------------------------------------- datagrams

def seal_datagram(aead, key, stream_id, packet_number, inner):
    header = struct.pack(">IQ", stream_id, packet_number)
    nonce = b"\x00\x00\x00\x00" + struct.pack(">Q", packet_number)
    return header + SEALERS[aead](key, nonce, header, inner)


def ping(seq, client_time_us):
    return struct.pack(">B3xIQ", KIND_PING, seq, client_time_us)


def pong(seq, client_time_us, host_receive_us, host_send_us):
    return struct.pack(">B3xIQQQ", KIND_PONG, seq, client_time_us, host_receive_us, host_send_us)


def probe(probe_id, token, datagram_bytes):
    assert len(token) == PROBE_TOKEN_BYTES
    inner = struct.pack(">BxH", KIND_PROBE, probe_id) + token
    padding = datagram_bytes - CLEAR_HEADER_BYTES - TAG_BYTES - len(inner)
    return inner + bytes(max(padding, 0))


def probe_ack(probe_id, datagram_bytes, token):
    assert len(token) == PROBE_TOKEN_BYTES
    return struct.pack(">BxHH", KIND_PROBE_ACK, probe_id, datagram_bytes) + token


def idle(state, newest_frame, send_time_us):
    return struct.pack(">BB2xII", KIND_IDLE, state, newest_frame, send_time_us)


def end(reason):
    return struct.pack(">BB2x", KIND_END, reason)


def audio(seq, send_time_us, capture_age_us, primary, previous=None):
    flags = AUDIO_REDUNDANT if previous is not None else 0
    header = struct.pack(">BBHIII", KIND_AUDIO, flags, len(primary), seq, send_time_us, capture_age_us)
    return header + primary + (previous or b"")


def video_header(flags, frame, ref_frame, frame_bytes, data_shards, parity_shards, shard,
                 send_time_us, capture_age_us):
    return struct.pack(">BB2xIIIHHH2xII", KIND_VIDEO, flags, frame, ref_frame, frame_bytes,
                       data_shards, parity_shards, shard, send_time_us, capture_age_us)


def report(flags, ack_frame, ack_mask, highest_frame, highest_packet, received_packets,
           echo_send_time_us, echo_arrival_us, hold_us, max_loss_run, pipeline_us, decode_10us, timing,
           gap_frame=0, needed=()):
    saturate = lambda value: min(value, 0xFFFF)
    out = struct.pack(">BBBBIIIIIIIHHHH", KIND_REPORT, flags, len(timing), len(needed),
                      ack_frame, ack_mask, highest_frame, highest_packet & 0xFFFFFFFF,
                      received_packets & 0xFFFFFFFF, echo_send_time_us & 0xFFFFFFFF,
                      echo_arrival_us & 0xFFFFFFFF, saturate(hold_us), saturate(max_loss_run),
                      saturate(pipeline_us), saturate(decode_10us))
    for entry in timing:
        out += struct.pack(">IIHH", entry["frame"], entry["firstArrivalUs"] & 0xFFFFFFFF,
                           saturate(entry["spanUs"]), saturate(entry["packets"]))
    if flags & REPORT_GAP:
        out += struct.pack(">I", gap_frame) + bytes(needed)
    return out


# ------------------------------------------------------------ GF(2^8), 0x11D

def _gf_tables():
    exp = [0] * 510
    log = [0] * 256
    value = 1
    for power in range(255):
        exp[power] = value
        log[value] = power
        value <<= 1
        if value & 0x100:
            value ^= 0x11D
    for power in range(255, 510):
        exp[power] = exp[power - 255]
    return exp, log


_GF_EXP, _GF_LOG = _gf_tables()


def gf_mul(a, b):
    if a == 0 or b == 0:
        return 0
    return _GF_EXP[_GF_LOG[a] + _GF_LOG[b]]


def gf_inv(a):
    if a == 0:
        raise ZeroDivisionError("zero has no inverse in GF(2^8)")
    return _GF_EXP[255 - _GF_LOG[a]]


def parity_coefficient(row, position):
    return gf_inv((255 - row) ^ position)


def parity_row(data_shards, shard_size, row):
    """data_shards: the block's data shards by position; short ones are zero-padded."""
    if row > 255 - len(data_shards):
        raise ValueError("no such parity row for a block of this size")
    out = bytearray(shard_size)
    for position, shard in enumerate(data_shards):
        coefficient = parity_coefficient(row, position)
        for index, byte in enumerate(shard):
            out[index] ^= gf_mul(coefficient, byte)
    return bytes(out)


def rebuild_block(block_size, shard_size, data_have, parity_have):
    """data_have: {position: bytes}; parity_have: {row: bytes}. Returns every data shard,
    each shard_size long (the caller trims the frame's last shard)."""
    missing = [position for position in range(block_size) if position not in data_have]
    rows = sorted(parity_have)[:len(missing)]
    if len(rows) < len(missing):
        raise ValueError("not enough shards to rebuild the block")
    padded = {position: shard + bytes(shard_size - len(shard)) for position, shard in data_have.items()}
    rhs = []
    for row in rows:
        acc = bytearray(parity_have[row])
        for position, shard in padded.items():
            coefficient = parity_coefficient(row, position)
            for index, byte in enumerate(shard):
                acc[index] ^= gf_mul(coefficient, byte)
        rhs.append(acc)
    matrix = [[parity_coefficient(row, position) for position in missing] for row in rows]
    size = len(missing)
    for column in range(size):
        pivot = next(r for r in range(column, size) if matrix[r][column])
        matrix[column], matrix[pivot] = matrix[pivot], matrix[column]
        rhs[column], rhs[pivot] = rhs[pivot], rhs[column]
        scale = gf_inv(matrix[column][column])
        matrix[column] = [gf_mul(scale, v) for v in matrix[column]]
        rhs[column] = bytearray(gf_mul(scale, v) for v in rhs[column])
        for r in range(size):
            factor = matrix[r][column]
            if r == column or factor == 0:
                continue
            matrix[r] = [a ^ gf_mul(factor, b) for a, b in zip(matrix[r], matrix[column])]
            rhs[r] = bytearray(a ^ gf_mul(factor, b) for a, b in zip(rhs[r], rhs[column]))
    rebuilt = dict(padded)
    for position, shard in zip(missing, rhs):
        rebuilt[position] = bytes(shard)
    return [rebuilt[position] for position in range(block_size)]


# -------------------------------------------------------------- the shard plan

def shard_plan(frame_bytes, shard_limit):
    data_shards = -(-frame_bytes // shard_limit)
    if not 1 <= data_shards <= MAX_DATA_SHARDS:
        raise ValueError("frame does not fit the lane")
    shard_size = -(-frame_bytes // data_shards)
    blocks = -(-data_shards // MAX_BLOCK_DATA_SHARDS)
    block_data = [-(-(data_shards - b) // blocks) for b in range(blocks)]
    return {"dataShards": data_shards, "shardSize": shard_size, "blocks": blocks, "blockData": block_data}


def cut_frame(frame, plan):
    size = plan["shardSize"]
    return [frame[i * size:(i + 1) * size] for i in range(plan["dataShards"])]


def flight_shards(frame, shard_limit, parity_shards):
    """Every shard of a first flight, in sending order: data, then parity."""
    plan = shard_plan(len(frame), shard_limit)
    data = cut_frame(frame, plan)
    blocks = plan["blocks"]
    by_block = [[data[i] for i in range(b, plan["dataShards"], blocks)] for b in range(blocks)]
    parity = [parity_row(by_block[p % blocks], plan["shardSize"], p // blocks) for p in range(parity_shards)]
    return plan, data + parity


def repair_shards(frame, plan, parity_shards, needed):
    """(shard number, block, row, bytes) for what a report asks for, block by block: rows the
    first flight did not carry. An empty `needed` means the viewer saw nothing of the frame."""
    blocks = plan["blocks"]
    data = cut_frame(frame, plan)
    counts = needed or plan["blockData"]
    out = []
    for block in range(blocks):
        shards = [data[i] for i in range(block, plan["dataShards"], blocks)]
        carried = len(range(block, parity_shards, blocks))
        for row in range(carried, carried + counts[block]):
            number = plan["dataShards"] + row * blocks + block
            out.append((number, block, row, parity_row(shards, plan["shardSize"], row)))
    return out


# ----------------------------------------------------------------- self-test

def _selftest():
    okm = hkdf_sha256_32(bytes.fromhex("0b" * 22), bytes.fromhex("000102030405060708090a0b0c"),
                         bytes.fromhex("f0f1f2f3f4f5f6f7f8f9"))
    assert okm.hex() == "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf", "RFC 5869 case 1"

    key = bytes(range(0x80, 0xA0))
    nonce = bytes.fromhex("070000004041424344454647")
    aad = bytes.fromhex("50515253c0c1c2c3c4c5c6c7")
    text = (b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the "
            b"future, sunscreen would be it.")
    sealed = chacha20poly1305_seal(key, nonce, aad, text)
    assert sealed[-16:].hex() == "1ae10b594f09e26a7e902ecbd0600691", "RFC 8439 2.8.2 tag"
    assert sealed[:16].hex() == "d31a8d34648e60db7b86afbc53ef7ec2", "RFC 8439 2.8.2 ciphertext"

    key = bytes.fromhex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308")
    nonce = bytes.fromhex("cafebabefacedbaddecaf888")
    aad = bytes.fromhex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
    text = bytes.fromhex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72"
                         "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39")
    sealed = aes256gcm_seal(key, nonce, aad, text)
    assert sealed[:16].hex() == "522dc1f099567d07f47f37a32a84427d", "GCM test case 16 ciphertext"
    assert sealed[-16:].hex() == "76fc6ece0f4e1768cddf8853bb2d551b", "GCM test case 16 tag"

    assert gf_mul(0x02, 0x80) == 0x1D and gf_mul(gf_inv(0x53), 0x53) == 1, "GF(2^8) with 0x11D"
    for block_size, shard_size in ((1, 5), (3, 16), (128, 7)):
        data = [bytes(((p * 37 + i * 11 + 3) & 0xFF) for i in range(shard_size)) for p in range(block_size)]
        rows = {row: parity_row(data, shard_size, row) for row in range(min(block_size, 255 - block_size) + 1)}
        lost = set(range(0, block_size, 2))
        have = {p: s for p, s in enumerate(data) if p not in lost}
        assert rebuild_block(block_size, shard_size, have, rows) == data, "rebuild"
    plan = shard_plan(300000, SHARD_LIMIT_START)
    assert sum(plan["blockData"]) == plan["dataShards"] and max(plan["blockData"]) <= MAX_BLOCK_DATA_SHARDS


# ------------------------------------------------------------------- vectors

def pattern(length, seed):
    """Deterministic test bytes any implementation can rebuild: no generator needed."""
    return bytes(((i * 131) + ((i >> 8) * 17) + seed) & 0xFF for i in range(length))


def _sha256(data):
    return hashlib.sha256(data).hexdigest()


def build_vectors():
    pairing_key = bytes(range(0x10, 0x30))
    stream_salt = bytes(range(0xA0, 0xB0))
    viewer_salt = bytes(range(0xC0, 0xD0))
    stream_id = 0xADC0FFEB
    keys = {"up": media_key(pairing_key, stream_salt, viewer_salt, stream_id, DIR_UP),
            "down": media_key(pairing_key, stream_salt, viewer_salt, stream_id, DIR_DOWN)}

    vectors = {
        "format": 1,
        "about": "Written by tools/screen-reference/screen_reference.py. Do not edit by hand.",
        "pattern": "pattern(length, seed): byte(i) = (i*131 + (i>>8)*17 + seed) & 0xFF",
        "rebuildsData": "data shard at position p = pattern(shardSize, seed + p)",
        "flightsData": "the frame = pattern(frameBytes, seed); shard n is sent at sendTimeUsBase + n*sendTimeUsStep "
                       "in packet firstPacketNumber + n",
        "repairsData": "the frame of the flight named, asked for by the report; shard n of the list is sent at "
                       "sendTimeUsBase + n*sendTimeUsStep in packet firstPacketNumber + n",
        "keys": {"pairingKey": pairing_key.hex(), "streamSalt": stream_salt.hex(),
                 "viewerSalt": viewer_salt.hex(), "viewerTag": viewer_tag(viewer_salt).hex(), "streamId": stream_id,
                 "up": keys["up"].hex(), "down": keys["down"].hex()},
    }

    timing = [{"frame": 1200, "firstArrivalUs": 20000123, "spanUs": 480, "packets": 34},
              {"frame": 1199, "firstArrivalUs": 19983456, "spanUs": 70000, "packets": 31}]
    small_token = bytes(range(0xD0, 0xD8))
    large_token = bytes(range(0xE0, 0xE8))
    messages = [
        ("ping", "up", 0, ping(1, 0x0000000102030405)),
        ("pong", "down", 0, pong(1, 0x0000000102030405, 2000001, 2000042)),
        ("probe-small", "down", 1, probe(0, small_token, 0)),
        ("probe-1472", "down", 2, probe(7, large_token, 1472)),
        ("probe-ack-small", "up", 5, probe_ack(0, 40, small_token)),
        ("probe-ack", "up", 1, probe_ack(7, 1472, large_token)),
        ("idle", "down", 3, idle(0, 1200, 0xFFFFFF00)),
        ("idle-blocked", "down", 4, idle(1, 1200, 12)),
        ("end-app-exited", "down", 5, end(1)),
        ("audio", "down", 6, audio(41, 5000000, 1800, pattern(96, 1))),
        ("audio-redundant", "down", 7, audio(42, 5005000, 1750, pattern(101, 2), pattern(96, 1))),
        ("report", "up", 2, report(0, 1200, 0xFFFFFFFF, 1200, 0x1_0000_0010, 0x1_0000_0003,
                                   5000000, 20000603, 350, 0, 4200, 0, timing)),
        ("report-gap", "up", 0x1_0000_0000, report(REPORT_GAP, 1198, 0x7FFFFFFF, 1201, 70000, 69990,
                                                   5016000, 0x1_0000_0203, 70000, 3, 5100, 0, timing[:1],
                                                   1199, (2, 0, 1))),
        ("report-gap-unseen", "up", 4, report(REPORT_GAP | REPORT_NEED_KEYFRAME, 0, 0, 2, 9, 7,
                                              40000, 15041200, 20, 2, 0, 0, [], 1, ())),
        ("report-nothing-to-echo", "up", 6, report(REPORT_NEED_KEYFRAME, 0, 0, 0, 1, 2,
                                                   0, 0, NOTHING_TO_ECHO, 0, 0, 0, [])),
        ("report-behind", "up", 7, report(REPORT_BEHIND, 1196, 0xFFFFFFFF, 1200, 71000, 70990,
                                          5033000, 20034000, 900, 0, 41000, 2150, timing)),
        ("report-slowest-decode", "up", 8, report(REPORT_BEHIND, 1190, 0xFFFFFFFF, 1200, 72000, 71990,
                                                  5049000, 20050100, 40, 0, 70000, 70000, [])),
    ]
    vectors["datagrams"] = []
    for name, direction, packet_number, inner in messages:
        for aead in ("chacha20poly1305", "aes256gcm"):
            vectors["datagrams"].append({
                "name": name, "aead": aead, "direction": direction, "packetNumber": packet_number,
                "inner": inner.hex(),
                "datagram": seal_datagram(aead, keys[direction], stream_id, packet_number, inner).hex(),
            })

    vectors["plans"] = []
    for frame_bytes, limit in ((1, 1140), (1139, 1140), (1140, 1140), (1141, 1140), (2281, 1140),
                               (40000, 1140), (145920, 1140), (145921, 1140), (300000, 1140),
                               (4669440, 1140), (1412, 1412), (1413, 1412), (180736, 1412),
                               (180737, 1412), (1000000, 1412)):
        plan = shard_plan(frame_bytes, limit)
        vectors["plans"].append({"frameBytes": frame_bytes, "shardLimit": limit, **plan})

    vectors["parity"] = []
    for block_size, shard_size, rows, seed in ((1, 9, (0, 1, 254), 3), (2, 16, (0, 1, 2, 253), 5),
                                               (5, 11, (0, 3, 250), 7), (128, 4, (0, 1, 127), 9)):
        data = [pattern(shard_size, seed + position) for position in range(block_size)]
        vectors["parity"].append({
            "blockDataShards": block_size, "shardSize": shard_size,
            "data": [shard.hex() for shard in data],
            "rows": [{"row": row, "parity": parity_row(data, shard_size, row).hex()} for row in rows],
        })
    short = [pattern(11, 40), pattern(11, 41), pattern(6, 42)]
    vectors["parity"].append({
        "blockDataShards": 3, "shardSize": 11,
        "data": [shard.hex() for shard in short],
        "rows": [{"row": row, "parity": parity_row(short, 11, row).hex()} for row in (0, 1)],
    })

    vectors["rebuilds"] = []
    for block_size, shard_size, lost, rows, seed in ((5, 11, (0, 4), (0, 3), 7), (5, 11, (1, 2, 3), (250, 0, 3), 7),
                                                     (128, 4, tuple(range(0, 128, 3)), tuple(range(43)), 9),
                                                     (1, 9, (0,), (254,), 3)):
        data = [pattern(shard_size, seed + position) for position in range(block_size)]
        parity = {row: parity_row(data, shard_size, row) for row in rows}
        have = {position: shard for position, shard in enumerate(data) if position not in lost}
        assert rebuild_block(block_size, shard_size, have, parity) == data
        vectors["rebuilds"].append({
            "blockDataShards": block_size, "shardSize": shard_size, "seed": seed,
            "lostPositions": list(lost),
            "parity": [{"row": row, "parity": parity[row].hex()} for row in rows],
            "dataSha256": _sha256(b"".join(data)),
        })

    vectors["flights"] = []
    for name, aead, frame_bytes, limit, parity_shards, flags, frame, ref_frame, first_packet in (
            ("one-shard", "chacha20poly1305", 700, 1140, 2, VIDEO_KEYFRAME, 1, 0, 10),
            ("p-frame", "aes256gcm", 40000, 1140, 8, 0, 2, 1, 13),
            ("p-frame-probed", "chacha20poly1305", 40000, 1412, 6, 0, 3, 2, 60),
            ("keyframe-three-blocks", "aes256gcm", 300000, 1140, 30, VIDEO_KEYFRAME, 4, 0, 100)):
        frame_data = pattern(frame_bytes, frame)
        plan, shards = flight_shards(frame_data, limit, parity_shards)
        datagrams = []
        for index, shard in enumerate(shards):
            header = video_header(flags, frame, ref_frame, frame_bytes, plan["dataShards"], parity_shards,
                                  index, 1000000 + index * 7, 4321)
            datagrams.append(seal_datagram(aead, keys["down"], stream_id, first_packet + index, header + shard))
        vectors["flights"].append({
            "name": name, "aead": aead, "frameBytes": frame_bytes, "seed": frame, "shardLimit": limit,
            "parityShards": parity_shards, "flags": flags, "frame": frame, "refFrame": ref_frame,
            "firstPacketNumber": first_packet, "sendTimeUsBase": 1000000, "sendTimeUsStep": 7,
            "captureAgeUs": 4321,
            **plan,
            "shardsSha256": _sha256(b"".join(shards)),
            "datagramsSha256": _sha256(b"".join(datagrams)),
            "firstDatagram": datagrams[0].hex(),
            "lastDatagram": datagrams[-1].hex(),
        })

    vectors["repairs"] = []
    for name, flight_name, flags, needed, highest, received, first_packet, report_packet in (
            ("two-blocks-of-three", "keyframe-three-blocks", VIDEO_KEYFRAME, (2, 0, 1), 393, 271, 394, 40),
            ("one-block", "p-frame", 0, (1,), 56, 35, 57, 41),
            ("nothing-seen", "one-shard", VIDEO_KEYFRAME, (), 13, 1, 14, 42)):
        flight = next(entry for entry in vectors["flights"] if entry["name"] == flight_name)
        aead = "chacha20poly1305"
        frame_data = pattern(flight["frameBytes"], flight["seed"])
        asked = report(REPORT_GAP, max(flight["frame"] - 1, 0), 0, flight["frame"],
                       highest, received, 1000000, 16000400, 400, 1, 4200, 0, [],
                       flight["frame"], needed)
        shards = []
        for index, (number, block, row, shard) in enumerate(
                repair_shards(frame_data, flight, flight["parityShards"], needed)):
            header = video_header(flags | VIDEO_REPAIR, flight["frame"], flight["refFrame"], flight["frameBytes"],
                                  flight["dataShards"], flight["parityShards"], number, 1010000 + index * 7, 14321)
            shards.append({
                "shard": number, "block": block, "row": row,
                "datagram": seal_datagram(aead, keys["down"], stream_id, first_packet + index, header + shard).hex(),
            })
        vectors["repairs"].append({
            "name": name, "flight": flight_name, "aead": aead,
            "reportPacketNumber": report_packet, "report": asked.hex(),
            "reportDatagram": seal_datagram(aead, keys["up"], stream_id, report_packet, asked).hex(),
            "flags": flags | VIDEO_REPAIR, "firstPacketNumber": first_packet,
            "sendTimeUsBase": 1010000, "sendTimeUsStep": 7, "captureAgeUs": 14321,
            "shards": shards,
        })
    return vectors


def render_json(vectors):
    return json.dumps(vectors, indent=1) + "\n"


def _cpp_string(text):
    """A C++ string literal, split so that no piece passes MSVC's 16 KB limit."""
    pieces = [text[i:i + 100] for i in range(0, len(text), 100)] or [""]
    return "\n        ".join(f'"{piece}"' for piece in pieces)


def render_header(vectors):
    lines = [
        "// SPDX-License-Identifier: LGPL-3.0-or-later",
        "// Written by tools/screen-reference/screen_reference.py. Do not edit by hand.",
        "// The same vectors as screen-v1.json, for C++ tests without a JSON parser.",
        "// Bytes are lowercase hex; pattern(length, seed): byte(i) = (i*131 + (i>>8)*17 + seed) & 0xFF.",
        "#pragma once",
        "",
        "#include <cstdint>",
        "#include <span>",
        "",
        "namespace screen_vectors {",
        "",
        "struct Datagram {",
        "    const char* name;",
        "    const char* aead;",
        "    bool up;",
        "    std::uint64_t packetNumber;",
        "    const char* inner;",
        "    const char* datagram;",
        "};",
        "",
        "struct Plan {",
        "    std::uint32_t frameBytes;",
        "    std::uint32_t shardLimit;",
        "    std::uint32_t dataShards;",
        "    std::uint32_t shardSize;",
        "    std::uint32_t blocks;",
        "    std::span<const std::uint16_t> blockData;",
        "};",
        "",
        "struct ParityRow {",
        "    std::uint32_t row;",
        "    const char* parity;",
        "};",
        "",
        "struct Parity {",
        "    std::uint32_t blockDataShards;",
        "    std::uint32_t shardSize;",
        "    std::span<const char* const> data;",
        "    std::span<const ParityRow> rows;",
        "};",
        "",
        "struct Rebuild {",
        "    std::uint32_t blockDataShards;",
        "    std::uint32_t shardSize;",
        "    std::uint32_t seed;",
        "    std::span<const std::uint16_t> lostPositions;",
        "    std::span<const ParityRow> parity;",
        "    const char* dataSha256;",
        "};",
        "",
        "struct Flight {",
        "    const char* name;",
        "    const char* aead;",
        "    std::uint32_t frameBytes;",
        "    std::uint32_t seed;",
        "    std::uint32_t shardLimit;",
        "    std::uint32_t parityShards;",
        "    std::uint8_t flags;",
        "    std::uint32_t frame;",
        "    std::uint32_t refFrame;",
        "    std::uint64_t firstPacketNumber;",
        "    std::uint32_t sendTimeUsBase;",
        "    std::uint32_t sendTimeUsStep;",
        "    std::uint32_t captureAgeUs;",
        "    std::uint32_t dataShards;",
        "    std::uint32_t shardSize;",
        "    std::uint32_t blocks;",
        "    const char* shardsSha256;",
        "    const char* datagramsSha256;",
        "    const char* firstDatagram;",
        "    const char* lastDatagram;",
        "};",
        "",
        "struct RepairShard {",
        "    std::uint32_t shard;",
        "    std::uint32_t block;",
        "    std::uint32_t row;",
        "    const char* datagram;",
        "};",
        "",
        "struct Repair {",
        "    const char* name;",
        "    const char* flight;",
        "    const char* aead;",
        "    std::uint64_t reportPacketNumber;",
        "    const char* report;",
        "    const char* reportDatagram;",
        "    std::uint8_t flags;",
        "    std::uint64_t firstPacketNumber;",
        "    std::uint32_t sendTimeUsBase;",
        "    std::uint32_t sendTimeUsStep;",
        "    std::uint32_t captureAgeUs;",
        "    std::span<const RepairShard> shards;",
        "};",
        "",
    ]
    keys = vectors["keys"]
    for name in ("pairingKey", "streamSalt", "viewerSalt", "viewerTag", "up", "down"):
        constant = "k" + name[0].upper() + name[1:] + ("Key" if name in ("up", "down") else "")
        lines.append(f'inline constexpr const char* {constant} = "{keys[name]}";')
    lines.append(f'inline constexpr std::uint32_t kStreamId = 0x{keys["streamId"]:08X}U;')
    lines.append("")

    lines.append("inline constexpr Datagram kDatagrams[] = {")
    for entry in vectors["datagrams"]:
        up = "true" if entry["direction"] == "up" else "false"
        lines.append(f'    {{"{entry["name"]}", "{entry["aead"]}", {up}, {entry["packetNumber"]}ULL,')
        lines.append(f'        {_cpp_string(entry["inner"])},')
        lines.append(f'        {_cpp_string(entry["datagram"])}}},')
    lines.append("};")
    lines.append("")

    for index, plan in enumerate(vectors["plans"]):
        counts = ", ".join(str(count) for count in plan["blockData"])
        lines.append(f"inline constexpr std::uint16_t kPlan{index}BlockData[] = {{{counts}}};")
    lines.append("inline constexpr Plan kPlans[] = {")
    for index, plan in enumerate(vectors["plans"]):
        lines.append(f'    {{{plan["frameBytes"]}U, {plan["shardLimit"]}U, {plan["dataShards"]}U, '
                     f'{plan["shardSize"]}U, {plan["blocks"]}U, kPlan{index}BlockData}},')
    lines.append("};")
    lines.append("")

    for index, entry in enumerate(vectors["parity"]):
        lines.append(f"inline constexpr const char* kParity{index}Data[] = {{")
        lines.extend(f'    "{shard}",' for shard in entry["data"])
        lines.append("};")
        lines.append(f"inline constexpr ParityRow kParity{index}Rows[] = {{")
        lines.extend(f'    {{{row["row"]}U, "{row["parity"]}"}},' for row in entry["rows"])
        lines.append("};")
    lines.append("inline constexpr Parity kParity[] = {")
    for index, entry in enumerate(vectors["parity"]):
        lines.append(f'    {{{entry["blockDataShards"]}U, {entry["shardSize"]}U, kParity{index}Data, '
                     f"kParity{index}Rows}},")
    lines.append("};")
    lines.append("")

    for index, entry in enumerate(vectors["rebuilds"]):
        lost = ", ".join(str(position) for position in entry["lostPositions"])
        lines.append(f"inline constexpr std::uint16_t kRebuild{index}Lost[] = {{{lost}}};")
        lines.append(f"inline constexpr ParityRow kRebuild{index}Parity[] = {{")
        lines.extend(f'    {{{row["row"]}U, "{row["parity"]}"}},' for row in entry["parity"])
        lines.append("};")
    lines.append("inline constexpr Rebuild kRebuilds[] = {")
    for index, entry in enumerate(vectors["rebuilds"]):
        lines.append(f'    {{{entry["blockDataShards"]}U, {entry["shardSize"]}U, {entry["seed"]}U, '
                     f'kRebuild{index}Lost, kRebuild{index}Parity,')
        lines.append(f'        "{entry["dataSha256"]}"}},')
    lines.append("};")
    lines.append("")

    lines.append("inline constexpr Flight kFlights[] = {")
    for entry in vectors["flights"]:
        lines.append(f'    {{"{entry["name"]}", "{entry["aead"]}", {entry["frameBytes"]}U, {entry["seed"]}U, '
                     f'{entry["shardLimit"]}U, {entry["parityShards"]}U, {entry["flags"]}U,')
        lines.append(f'        {entry["frame"]}U, {entry["refFrame"]}U, {entry["firstPacketNumber"]}ULL, '
                     f'{entry["sendTimeUsBase"]}U, {entry["sendTimeUsStep"]}U, {entry["captureAgeUs"]}U,')
        lines.append(f'        {entry["dataShards"]}U, {entry["shardSize"]}U, {entry["blocks"]}U,')
        lines.append(f'        "{entry["shardsSha256"]}",')
        lines.append(f'        "{entry["datagramsSha256"]}",')
        lines.append(f'        {_cpp_string(entry["firstDatagram"])},')
        lines.append(f'        {_cpp_string(entry["lastDatagram"])}}},')
    lines.append("};")
    lines.append("")

    for index, entry in enumerate(vectors["repairs"]):
        lines.append(f"inline constexpr RepairShard kRepair{index}Shards[] = {{")
        for shard in entry["shards"]:
            lines.append(f'    {{{shard["shard"]}U, {shard["block"]}U, {shard["row"]}U,')
            lines.append(f'        {_cpp_string(shard["datagram"])}}},')
        lines.append("};")
    lines.append("inline constexpr Repair kRepairs[] = {")
    for index, entry in enumerate(vectors["repairs"]):
        lines.append(f'    {{"{entry["name"]}", "{entry["flight"]}", "{entry["aead"]}", '
                     f'{entry["reportPacketNumber"]}ULL,')
        lines.append(f'        {_cpp_string(entry["report"])},')
        lines.append(f'        {_cpp_string(entry["reportDatagram"])},')
        lines.append(f'        {entry["flags"]}U, {entry["firstPacketNumber"]}ULL, {entry["sendTimeUsBase"]}U, '
                     f'{entry["sendTimeUsStep"]}U, {entry["captureAgeUs"]}U, kRepair{index}Shards}},')
    lines.append("};")
    lines.append("")
    lines.append("}  // namespace screen_vectors")
    return "\n".join(lines) + "\n"


def main(argv):
    _selftest()
    if argv == ["--selftest"]:
        print("selftest ok")
        return 0
    directory = DEFAULT_DIR
    if len(argv) == 3 and argv[1] == "--dir":
        directory = pathlib.Path(argv[2])
        argv = argv[:1]
    if argv not in (["--write"], ["--check"]):
        print(__doc__, file=sys.stderr)
        return 2
    vectors = build_vectors()
    files = {JSON_NAME: render_json(vectors), HEADER_NAME: render_header(vectors)}
    if argv == ["--write"]:
        directory.mkdir(parents=True, exist_ok=True)
        for name, text in files.items():
            (directory / name).write_text(text)
            print(f"wrote {directory / name}")
        return 0
    stale = [name for name, text in files.items()
             if not (directory / name).is_file() or (directory / name).read_text() != text]
    for name in stale:
        print(f"{directory / name} is not what the reference writes; run with --write", file=sys.stderr)
    if not stale:
        print("vectors current")
    return 1 if stale else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
