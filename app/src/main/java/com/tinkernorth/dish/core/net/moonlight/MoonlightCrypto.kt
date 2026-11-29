// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// Client side of the Moonlight (GameStream) crypto (Wolf docs
// protocols/http-pairing.adoc and control-specs.adoc). Pure JVM APIs (JCA
// only, no BouncyCastle) so every step unit-tests against Wolf's captured
// vectors. X.509 identity generation is deliberately NOT here: this file
// only consumes cert-signature bytes and keys the caller supplies, so it stays
// host-testable with no Android keystore. The Moonlight path mirrors how
// core/net/SessionCrypto.kt keeps the protocol-1 crypto
// pure and pushes identity to the edges.

private const val AES_KEY_LEN = 16
const val GCM_TAG_LEN = 16

private const val PIN_DIGITS = 4
private const val PIN_RANGE = 10_000

private val secureRandom = SecureRandom()

fun randomBytes(length: Int): ByteArray = ByteArray(length).also { secureRandom.nextBytes(it) }

/**
 * The pairing PIN shown to the user, who types it into the host: four digits, 0 to 9, in every
 * locale. [pairingKey] hashes these characters as ASCII and the host hashes what was typed, so
 * the two keys agree only when both sides hold the same ASCII digits. A format string would
 * write them in the digits of the phone's language (Arabic-Indic on a phone set to Arabic, and
 * so on), which the user cannot type into a host and ASCII cannot carry.
 */
fun randomPin(): String = secureRandom.nextInt(PIN_RANGE).toString().padStart(PIN_DIGITS, '0')

fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").run {
        for (p in parts) update(p)
        digest()
    }

/**
 * Pairing AES key = SHA-256(salt || pin)[:16] (Wolf moonlight.cpp
 * gen_aes_key). [salt] is the raw 16 random bytes the client generated in
 * phase 1; [pin] is the 4-digit ASCII string shown to the user.
 */
fun pairingKey(
    salt: ByteArray,
    pin: String,
): ByteArray = sha256(salt, pin.toByteArray(Charsets.US_ASCII)).copyOf(AES_KEY_LEN)

// AES-128-ECB, no padding: the pairing challenge blobs are exact 16-byte
// multiples, so PKCS padding would corrupt the round-trip (Wolf uses
// padding=false for the challenge exchange).
fun aesEcbEncrypt(
    key: ByteArray,
    data: ByteArray,
): ByteArray = ecb(Cipher.ENCRYPT_MODE, key, data)

fun aesEcbDecrypt(
    key: ByteArray,
    data: ByteArray,
): ByteArray = ecb(Cipher.DECRYPT_MODE, key, data)

// Marker: lint's GetInstance rejects ECB as a mode, rightly for data. Here it is the block
// primitive the Moonlight pairing protocol prescribes (Wolf moonlight.cpp: the challenge and
// the server-challenge response are AES-128-ECB blobs), and a client that used any other mode
// could not pair with a Sunshine or Wolf host. The fix is a protocol revision upstream.
@Suppress("GetInstance")
private fun ecb(
    mode: Int,
    key: ByteArray,
    data: ByteArray,
): ByteArray =
    Cipher.getInstance("AES/ECB/NoPadding").run {
        init(mode, SecretKeySpec(key, "AES"))
        doFinal(data)
    }

/** RSA-SHA256 PKCS#1 v1.5 signature over [data] (Wolf crypto sign()). */
fun signRsaSha256(
    privateKey: PrivateKey,
    data: ByteArray,
): ByteArray =
    Signature.getInstance("SHA256withRSA").run {
        initSign(privateKey)
        update(data)
        sign()
    }

fun verifyRsaSha256(
    publicKey: PublicKey,
    data: ByteArray,
    signature: ByteArray,
): Boolean =
    Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update(data)
        verify(signature)
    }

/** Constant-time compare so a hash/tag check does not leak via timing. */
fun constantTimeEquals(
    a: ByteArray,
    b: ByteArray,
): Boolean = MessageDigest.isEqual(a, b)
