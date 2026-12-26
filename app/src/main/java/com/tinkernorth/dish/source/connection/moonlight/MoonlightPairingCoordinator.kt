// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.core.net.moonlight.MoonlightApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.MoonlightPairing
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.appList
import com.tinkernorth.dish.core.net.moonlight.pairHttp
import com.tinkernorth.dish.core.net.moonlight.pairHttps
import com.tinkernorth.dish.core.net.moonlight.parseAppList
import com.tinkernorth.dish.core.net.moonlight.parseMoonlightCert
import com.tinkernorth.dish.core.net.moonlight.parsePairReply
import com.tinkernorth.dish.core.net.moonlight.parseServerInfo
import com.tinkernorth.dish.core.net.moonlight.parseStatus
import com.tinkernorth.dish.core.net.moonlight.randomPin
import com.tinkernorth.dish.core.net.moonlight.serverInfoHttp
import com.tinkernorth.dish.core.net.moonlight.serverInfoHttps
import com.tinkernorth.dish.repository.RememberedMoonlightRepository
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.cert.X509Certificate

internal interface MoonlightPairingCallbacks {
    fun keepFirstUniqueId(
        hostId: String,
        info: ServerInfo,
    )

    fun markVerified(hostId: String)

    fun rememberPaired(
        host: MoonlightHost,
        paired: Boolean,
        answeredUniqueId: String,
    )
}

// Owns Moonlight host probing, app-list fetching, and the 5-phase PIN pairing handshake.
internal class MoonlightPairingCoordinator(
    private val ioDispatcher: CoroutineDispatcher,
    private val gateway: MoonlightHttpGateway,
    private val identity: MoonlightIdentity,
    private val deviceIdentity: MoonlightDeviceIdentity,
    private val store: RememberedMoonlightRepository,
    private val hostFacts: MoonlightHostFactsStore,
    private val epochs: MoonlightHostEpochs,
    private val events: MutableSharedFlow<MoonlightConnectionEvent>,
    private val callbacks: MoonlightPairingCallbacks,
) {
    private val deviceId: String get() = deviceIdentity.deviceId

    fun probeServerInfo(
        address: String,
        httpPort: Int,
    ): ServerInfo? = serverInfoIn(gateway.getHttp(serverInfoHttp(address, httpPort, deviceId)))

    suspend fun probe(host: MoonlightHost): MoonlightProbe =
        withContext(ioDispatcher) {
            val epoch = epochs.current(host.id)
            val plain = plainServerInfo(host)
            val isKept = epochs.writeUnlessForgotten(host.id, epoch) { plain?.let { keepWhatItSaid(host.id, it) } }
            if (!isKept) return@withContext FORGOTTEN
            // Holding a pairing is the paired flag, never a non-empty uniqueid: real hosts
            // publish no uniqueid TXT record at all.
            val record = store.get(host.id)?.takeIf { it.paired }
            val storedId = record?.uniqueId.orEmpty()
            if (plain == null) {
                return@withContext MoonlightProbe(
                    trust = if (record == null) MoonlightTrustState.UNREACHABLE else MoonlightTrustState.REMEMBERED,
                )
            }
            if (storedId.isNotEmpty() && plain.uniqueId.isNotEmpty() && plain.uniqueId != storedId) {
                Log.i(TAG, "${host.address} answers as another machine than the one remembered there: host replaced")
                return@withContext MoonlightProbe(trust = MoonlightTrustState.REPLACED)
            }
            probeOverMutualTls(host.withHttpsPortFrom(plain), holdsAPairing = record != null, epoch)
        }

    suspend fun pairHost(host: MoonlightHost): Boolean =
        withContext(ioDispatcher) {
            Log.i(TAG, "pair requested for ${host.address} (${host.id})")
            val epoch = epochs.current(host.id)
            // A host that does not answer holds these questions to their whole budget. A Cancel hangs
            // them up and ends the pairing before it records or shows anything.
            val check = hangingUpOnCancel { line -> checkTrust(host, line) }
            when {
                // A Forget while the host was being asked ends the pairing the same way: the answer
                // is about a host this device no longer holds.
                epochs.forgottenSince(host.id, epoch) -> false
                check.trusted -> {
                    // Confirming trust is a pairing outcome and persists like one: a device that forgot
                    // a host the host still trusts is answered here without a PIN.
                    Log.i(TAG, "${host.address} already trusts this device; recording the pairing")
                    val isKept = epochs.writeUnlessForgotten(host.id, epoch) { keepTheTrust(check.answering) }
                    if (isKept) events.emit(MoonlightConnectionEvent.Paired(check.answering))
                    isKept
                }
                else -> pair(check.answering, epoch)
            }
        }

    private fun keepWhatItSaid(
        hostId: String,
        info: ServerInfo,
    ) {
        hostFacts.note(hostId, info)
        callbacks.keepFirstUniqueId(hostId, info)
    }

    private fun keepTheTrust(host: MoonlightHost) {
        callbacks.markVerified(host.id)
        callbacks.rememberPaired(host, paired = true, answeredUniqueId = host.uniqueId)
    }

    fun fetchAppList(host: MoonlightHost): List<MoonlightApp> {
        val reply = gateway.getHttps(appList(host.address, host.httpsPort, deviceId), host.id)
        // A refusal, in the status line or in the body, lists nothing, and neither does a reply that
        // does not parse: none of them says anything about what the host can start.
        val status = parseStatus(reply.body)
        val isAList = reply.ok && status?.ok == true
        val hostStatus = status?.code?.toString() ?: "unreadable"
        if (!isAList) throw IOException("no app list from ${host.address}: HTTP ${reply.status}, host $hostStatus")
        return parseAppList(reply.body)
    }

    private fun plainServerInfo(host: MoonlightHost): ServerInfo? =
        serverInfoIn(gateway.getHttp(serverInfoHttp(host.address, host.httpPort, deviceId)))

    // The half of [probe] only a paired device is answered on, and the only proof a pairing still
    // stands. It stops, writing nothing, once the host is forgotten since [epoch].
    private fun probeOverMutualTls(
        host: MoonlightHost,
        holdsAPairing: Boolean,
        epoch: Int,
    ): MoonlightProbe {
        // The plaintext PairStatus is not an answer about pairing: Sunshine computes it only
        // on the mutual-TLS route and hands every plaintext caller a 0.
        val secure = gateway.getHttps(serverInfoHttps(host.address, host.httpsPort, deviceId), host.id)
        if (epochs.forgottenSince(host.id, epoch)) return forgottenWhileAsked(host.id)
        val untrusted = if (holdsAPairing) MoonlightTrustState.TRUST_LOST else MoonlightTrustState.NOT_PAIRED
        val info =
            if (!secure.ok) {
                Log.i(TAG, "${host.address} refused mutual TLS (HTTP ${secure.status}): $untrusted")
                null
            } else {
                parseServerInfo(secure.body)
            }
        epochs.writeUnlessForgotten(host.id, epoch) { info?.let { hostFacts.note(host.id, it) } }
        if (info?.paired != true) {
            if (secure.ok) Log.i(TAG, "${host.address} answered mutual TLS unpaired: $untrusted")
            return MoonlightProbe(trust = untrusted)
        }
        val apps = runCatching { fetchAppList(host) }.getOrNull()
        val isKept = epochs.writeUnlessForgotten(host.id, epoch) { callbacks.markVerified(host.id) }
        if (!isKept) return forgottenWhileAsked(host.id)
        return MoonlightProbe(
            trust = MoonlightTrustState.PAIRED,
            apps = apps.orEmpty(),
            appsFetched = apps != null,
            appsFailed = apps == null,
            ownSession = info.currentGame != 0,
            currentAppId = info.currentGame.takeIf { it != 0 }?.toString(),
        )
    }

    // Mutual TLS pins the certificate of whoever answers, on first use, so an answer that came after
    // the forget left a pin. One with a record behind it belongs to a host added again since.
    private fun forgottenWhileAsked(hostId: String): MoonlightProbe {
        epochs.alone { if (store.get(hostId) == null) gateway.forgetPin(hostId) }
        return FORGOTTEN
    }

    private class TrustCheck(
        val answering: MoonlightHost,
        val trusted: Boolean,
    )

    private fun checkTrust(
        host: MoonlightHost,
        line: CallLine,
    ): TrustCheck {
        val answering = answeringNow(host, line)
        return TrustCheck(answering, isPaired(answering, line))
    }

    // The host with the uniqueid it answers with now, which is the machine a pairing proves,
    // whoever answered at this address before; with the one remembered, when it does not answer.
    // The caller's copy may have been read before the last pairing named another machine.
    private fun answeringNow(
        host: MoonlightHost,
        line: CallLine,
    ): MoonlightHost {
        val answer = serverInfoIn(gateway.getHttpOn(line, serverInfoHttp(host.address, host.httpPort, deviceId)))
        val answered = answer?.uniqueId.orEmpty()
        val remembered = store.get(host.id)?.uniqueId.orEmpty()
        return host.withHttpsPortFrom(answer).copy(uniqueId = answered.ifEmpty { remembered })
    }

    private fun isPaired(
        host: MoonlightHost,
        line: CallLine,
    ): Boolean {
        val reply = gateway.getHttpsOn(line, serverInfoHttps(host.address, host.httpsPort, deviceId), host.id)
        if (!reply.ok) {
            Log.i(TAG, "${host.address} did not answer mutual TLS (HTTP ${reply.status}): a PIN is needed")
            return false
        }
        val paired = parseServerInfo(reply.body)?.paired == true
        Log.i(TAG, "${host.address} answered mutual TLS, PairStatus paired=$paired")
        return paired
    }

    // The host stopped a pairing phase short: a missing field or a challenge that did not
    // verify. Its message is the reason the user sees.
    private class PairingRefused(
        reason: String,
    ) : Exception(reason)

    private suspend fun pair(
        host: MoonlightHost,
        epoch: Int,
    ): Boolean {
        val pin = randomPin()
        Log.i(TAG, "pairing ${host.address}: PIN issued, phase 1 will wait up to ${PAIR_WAIT_S}s for it")
        events.emit(MoonlightConnectionEvent.PairingPinReady(host, pin))
        val pairing = MoonlightPairing(identity, pin)
        val phases = runCatching { hangingUpOnCancel { line -> runPairingPhases(host, pairing, line) } }
        // A cancelled pairing is the user's own doing, not a refusal, and ends here with nothing
        // written: the hung-up phase would otherwise read as "the host did not accept the PIN".
        currentCoroutineContext().ensureActive()
        if (epochs.forgottenSince(host.id, epoch)) return false
        return finishPairing(host, phases, epoch)
    }

    private suspend fun finishPairing(
        host: MoonlightHost,
        phases: Result<X509Certificate>,
        epoch: Int,
    ): Boolean {
        val proven = phases.getOrNull()
        if (proven != null) {
            Log.i(TAG, "paired with ${host.address}")
            val isKept = epochs.writeUnlessForgotten(host.id, epoch) { keepThePairing(host, proven) }
            if (isKept) events.emit(MoonlightConnectionEvent.Paired(host))
            return isKept
        }
        val failure = checkNotNull(phases.exceptionOrNull())
        if (failure !is PairingRefused) Log.w(TAG, "pairing failed for ${host.address}: ${failure.message}", failure)
        return pairingRefused(host, failure.message ?: failure.javaClass.simpleName)
    }

    private fun keepThePairing(
        host: MoonlightHost,
        proven: X509Certificate,
    ) {
        gateway.pinProven(host.id, proven)
        callbacks.rememberPaired(host, paired = true, answeredUniqueId = host.uniqueId)
    }

    // Phases 1 to 5 in order, on one line; any phase the host cuts short throws PairingRefused.
    // Hands back the host certificate the pairing proved.
    private fun runPairingPhases(
        host: MoonlightHost,
        pairing: MoonlightPairing,
        line: CallLine,
    ): X509Certificate {
        val p1 =
            gateway.getHttpOn(
                line,
                pairHttp(host.address, host.httpPort, pairing.phase1Params(deviceId)),
                MoonlightHttpGateway.PAIR_PIN_TIMEOUT_MS,
            )
        val cert =
            required(parsePairReply(p1.body)?.plainCert) { "phase 1 returned no host certificate (${hostSaid(p1)})" }
        val certificatePem = String(hexToBytes(cert), Charsets.US_ASCII)
        pairing.onPhase1(certificatePem)

        val p2 = gateway.getHttpOn(line, pairHttp(host.address, host.httpPort, pairing.phase2Params(deviceId)))
        val challenge =
            required(parsePairReply(p2.body)?.challengeResponse) { "phase 2 returned no challenge response (${hostSaid(p2)})" }
        verified(pairing.onPhase2(challenge)) { "phase 2 challenge did not verify (wrong PIN)" }

        val p3 = gateway.getHttpOn(line, pairHttp(host.address, host.httpPort, pairing.phase3Params(deviceId)))
        val secret =
            required(parsePairReply(p3.body)?.pairingSecret) { "phase 3 returned no pairing secret (${hostSaid(p3)})" }
        verified(pairing.onPhase3(secret)) { "phase 3 signature did not verify" }

        val p4 = gateway.getHttpOn(line, pairHttp(host.address, host.httpPort, pairing.phase4Params(deviceId)))
        verified(parsePairReply(p4.body)?.paired == true) { "phase 4 did not confirm the pairing (${hostSaid(p4)})" }

        val proven = parseMoonlightCert(certificatePem)
        val p5 = gateway.getHttpsTrustingOn(line, pairHttps(host.address, host.httpsPort, pairing.phase5Params(deviceId)), proven)
        verified(parsePairReply(p5.body)?.paired == true) { "phase 5 did not confirm the pairing over mutual TLS (${hostSaid(p5)})" }
        return proven
    }

    private fun <T : Any> required(
        value: T?,
        reason: () -> String,
    ): T = value ?: throw PairingRefused(reason())

    private fun verified(
        holds: Boolean,
        reason: () -> String,
    ) {
        if (!holds) throw PairingRefused(reason())
    }

    private suspend fun pairingRefused(
        host: MoonlightHost,
        reason: String,
    ): Boolean {
        Log.w(TAG, "pairing refused by ${host.address}: $reason")
        events.emit(MoonlightConnectionEvent.PairingFailed(host, reason))
        return false
    }

    private companion object {
        const val TAG = "MoonlightConnectionMgr"
        const val PAIR_WAIT_S = MoonlightHttpGateway.PAIR_PIN_TIMEOUT_MS / 1000
        val FORGOTTEN = MoonlightProbe(trust = MoonlightTrustState.NOT_PAIRED)
    }
}
