// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.bestEffort
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

// Parses the XML the Moonlight host returns from /serverinfo, /pair and
// /applist (Wolf moonlight.cpp). Uses the platform DOM parser (present on
// Android and the host JVM), so it is exercised in unit tests with no network.

// ServerCodecModeSupport bitmask flags (Wolf / Sunshine / Apollo).
const val CODEC_SUPPORT_H264 = 0x0001
const val CODEC_SUPPORT_HEVC = 0x0100
const val CODEC_SUPPORT_HEVC_HDR10 = 0x0200
const val CODEC_SUPPORT_HEVC_YUV444 = 0x0400
const val CODEC_SUPPORT_AV1 = 0x10000
const val CODEC_SUPPORT_AV1_HDR10 = 0x20000
const val CODEC_SUPPORT_AV1_YUV444 = 0x40000

enum class MoonlightVendor(
    val wire: String,
) {
    APOLLO("apollo"),
    VIBEPOLLO("vibepollo"),
    SUNSHINE("sunshine"),
    WOLF("wolf"),
    PUNKTFUNK("punktfunk"),
    MOONLIGHT_HOST("moonlight"),
}

data class ServerInfo(
    val hostname: String,
    val uniqueId: String,
    val pairStatus: Int,
    val currentGame: Int,
    val state: String,
    val httpsPort: Int?,
    val externalPort: Int?,
    val mac: String?,
    val localIp: String?,
    val appVersion: String? = null,
    val gfeVersion: String? = null,
    val serverCodecModeSupport: Int = 0,
    val supportsVirtualDisplay: Boolean = false,
    val supportsDoubleRefresh: Boolean = false,
    val supportsOtpPairing: Boolean = false,
    val viewOnlyPermission: Boolean = false,
    val vendorHint: String? = null,
) {
    val paired: Boolean get() = pairStatus == 1
    val busy: Boolean get() = currentGame != 0 || state.endsWith("SERVER_BUSY")
    val vendor: MoonlightVendor get() = detectMoonlightVendor(this)
    val supportsHevc: Boolean get() = (serverCodecModeSupport and CODEC_SUPPORT_HEVC) != 0
    val supportsHevcHdr10: Boolean get() = (serverCodecModeSupport and CODEC_SUPPORT_HEVC_HDR10) != 0
    val supportsAv1: Boolean get() = (serverCodecModeSupport and CODEC_SUPPORT_AV1) != 0
    val supportsAv1Hdr10: Boolean get() = (serverCodecModeSupport and CODEC_SUPPORT_AV1_HDR10) != 0
    val supportsYuv444: Boolean
        get() = (serverCodecModeSupport and (CODEC_SUPPORT_HEVC_YUV444 or CODEC_SUPPORT_AV1_YUV444)) != 0
}

fun detectMoonlightVendor(info: ServerInfo): MoonlightVendor {
    val combined = listOfNotNull(info.vendorHint, info.gfeVersion, info.appVersion, info.hostname).joinToString(" ").lowercase()
    return when {
        "vibepollo" in combined -> MoonlightVendor.VIBEPOLLO
        "apollo" in combined || info.supportsVirtualDisplay || info.supportsOtpPairing -> MoonlightVendor.APOLLO
        "punktfunk" in combined -> MoonlightVendor.PUNKTFUNK
        "wolf" in combined -> MoonlightVendor.WOLF
        "sunshine" in combined || info.serverCodecModeSupport != 0 -> MoonlightVendor.SUNSHINE
        else -> MoonlightVendor.MOONLIGHT_HOST
    }
}

data class MoonlightApp(
    val id: String,
    val title: String,
    val hdrSupported: Boolean,
)

/**
 * The application-level result every Moonlight XML reply carries on its root
 * element, independent of the HTTP status the transport reported.
 *
 * A HOST SAYS NO IN THE BODY, NOT IN THE STATUS LINE. Measured against a
 * live Sunshine host: asking /launch to start a second app answers HTTP 200
 * with `<root status_code="400" status_message="An app is already running on
 * this host"><resume>0</resume></root>`. Code that reads only the HTTP status
 * treats that refusal as a success and then fails further downstream on the
 * missing sessionUrl0, naming the wrong thing. Read this instead.
 */
data class Status(
    val code: Int,
    val message: String,
    val resume: Boolean,
) {
    val ok: Boolean get() = code in 200..299

    /**
     * The host already has an app running, so it will not start another.
     * Either /resume that session (when [resume] is set) or /cancel it.
     */
    val appAlreadyRunning: Boolean get() = !ok && message.contains(ALREADY_RUNNING, ignoreCase = true)
}

/**
 * The root element's status, or null when the reply is not parsable XML. A
 * reply with no status_code attribute at all is read as success, which is
 * what a host that answers plainly (Wolf's /applist) sends. One that names a
 * status_code that is not a number is read as a failure: a garbled answer is
 * not a yes.
 */
fun parseStatus(xml: String): Status? {
    val root = rootOf(xml) ?: return null
    val namesAStatus = root.hasAttribute(STATUS_CODE)
    val namedCode = root.getAttribute(STATUS_CODE).toIntOrNull() ?: UNREADABLE_STATUS
    val code = if (namesAStatus) namedCode else DEFAULT_OK
    return Status(
        code = code,
        message = root.getAttribute("status_message").orEmpty(),
        resume = (childInt(root, "resume") ?: 0) == 1,
    )
}

/** A /pair phase reply: `paired` plus whichever field that phase carries. */
data class PairReply(
    val paired: Boolean,
    val plainCert: String?,
    val challengeResponse: String?,
    val pairingSecret: String?,
    val statusMessage: String?,
)

fun parseServerInfo(xml: String): ServerInfo? {
    val root = rootOf(xml) ?: return null
    val vendor = parseVendorFacts(root)
    return ServerInfo(
        hostname = childText(root, "hostname").orEmpty(),
        uniqueId = childText(root, "uniqueid").orEmpty(),
        pairStatus = childInt(root, "PairStatus") ?: 0,
        currentGame = childInt(root, "currentgame") ?: 0,
        state = childText(root, "state").orEmpty(),
        httpsPort = childInt(root, "HttpsPort"),
        externalPort = childInt(root, "ExternalPort"),
        mac = childText(root, "mac"),
        localIp = childText(root, "LocalIP"),
        appVersion = childText(root, "appversion"),
        gfeVersion = childText(root, "GfeVersion"),
        serverCodecModeSupport = childInt(root, "ServerCodecModeSupport") ?: 0,
        supportsVirtualDisplay = vendor.virtualDisplay,
        supportsDoubleRefresh = vendor.doubleRefresh,
        supportsOtpPairing = vendor.otpSupported,
        viewOnlyPermission = vendor.viewOnly,
        vendorHint = vendor.vendorHint,
    )
}

private data class ParsedVendorFacts(
    val virtualDisplay: Boolean,
    val doubleRefresh: Boolean,
    val otpSupported: Boolean,
    val viewOnly: Boolean,
    val vendorHint: String?,
)

private fun parseVendorFacts(root: Element): ParsedVendorFacts {
    val apolloVer = childText(root, "apollo_version")
    val vibepolloVer = childText(root, "vibepollo_version")
    val hasApolloFamily = apolloVer != null || vibepolloVer != null
    val permissions = childInt(root, "Permissions")
    val viewOnly = permissions != null && permissions != 0 && (permissions and APOLLO_INPUT_PERMISSION_MASK) == 0
    val vendorHint =
        when {
            vibepolloVer != null -> "vibepollo $vibepolloVer"
            apolloVer != null -> "apollo $apolloVer"
            else -> childText(root, "ServerSoftware") ?: childText(root, "software")
        }
    return ParsedVendorFacts(
        virtualDisplay = (childInt(root, "VirtualDisplay") ?: 0) == 1 || hasApolloFamily,
        doubleRefresh = (childInt(root, "DoubleRefresh") ?: 0) == 1 || hasApolloFamily,
        otpSupported = (childInt(root, "OtpSupported") ?: 0) == 1 || hasApolloFamily,
        viewOnly = viewOnly,
        vendorHint = vendorHint,
    )
}

fun parsePairReply(xml: String): PairReply? {
    val root = rootOf(xml) ?: return null
    return PairReply(
        paired = (childInt(root, "paired") ?: 0) == 1,
        plainCert = childText(root, "plaincert"),
        challengeResponse = childText(root, "challengeresponse"),
        pairingSecret = childText(root, "pairingsecret"),
        statusMessage = root.getAttribute("status_message").takeIf { it.isNotEmpty() },
    )
}

fun parseAppList(xml: String): List<MoonlightApp> {
    val root = rootOf(xml) ?: return emptyList()
    val apps = mutableListOf<MoonlightApp>()
    val nodes = root.getElementsByTagName("App")
    for (i in 0 until nodes.length) {
        val el = nodes.item(i) as? Element ?: continue
        val id = childText(el, "ID") ?: continue
        apps +=
            MoonlightApp(id = id, title = childText(el, "AppTitle").orEmpty(), hdrSupported = (childInt(el, "IsHdrSupported") ?: 0) == 1)
    }
    return apps
}

private fun rootOf(xml: String): Element? =
    runCatching {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                // Harden the parser: this input comes off the network. Each
                // switch is best-effort because the two parsers this code runs
                // on do not admit the same ones. Android's
                // DocumentBuilderFactoryImpl recognizes only the SAX namespaces
                // and validation features and throws ParserConfigurationException
                // for everything else, so demanding the Apache DTD switch here
                // would abort EVERY parse on device (returning null out of this
                // runCatching) while still passing on the JVM, where Xerces does
                // support it. That is a silent, device-only failure, so the
                // portable guarantee is enforced below instead.
                harden(DISALLOW_DOCTYPE, true)
                harden(EXTERNAL_GENERAL_ENTITIES, false)
                harden(EXTERNAL_PARAMETER_ENTITIES, false)
                isExpandEntityReferences = false
            }
        val builder =
            factory.newDocumentBuilder().apply {
                // The half that always holds, whatever the factory would admit:
                // every external entity resolves to nothing, so no DTD or entity
                // in a host's reply can make the parser read a file or open a
                // connection. This is the actual XXE gate.
                setEntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
            }
        builder.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8))).documentElement
    }.getOrNull()

/** Applies one parser switch, tolerating a parser that cannot express it. */
private fun DocumentBuilderFactory.harden(
    feature: String,
    value: Boolean,
) {
    bestEffort { setFeature(feature, value) }
}

// A reply that names no status_code is a plain success.
private const val DEFAULT_OK = 200
private const val APOLLO_INPUT_PERMISSION_MASK = 0x00FF0000

// Outside every HTTP class, so Status.ok is false for a status_code that is not a number.
private const val UNREADABLE_STATUS = -1
private const val STATUS_CODE = "status_code"
private const val ALREADY_RUNNING = "already running"

private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
private const val EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities"
private const val EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities"

private fun childText(
    parent: Element,
    tag: String,
): String? {
    val nodes = parent.getElementsByTagName(tag)
    if (nodes.length == 0) return null
    return nodes
        .item(0)
        .textContent
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

private fun childInt(
    parent: Element,
    tag: String,
): Int? = childText(parent, tag)?.toIntOrNull()
