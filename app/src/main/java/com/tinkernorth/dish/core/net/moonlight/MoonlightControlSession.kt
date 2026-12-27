// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.enet.EnetClient
import com.tinkernorth.dish.core.net.moonlight.enet.MillisClock

/**
 * Drives the Moonlight control stream: the ENet connect handshake, the reliable
 * CONTROLLER_MULTI / ping / termination sends, and the inbound rumble / trigger
 * / motion / LED events. Composes the pure pieces ([EnetClient],
 * [MoonlightHotSealer], [MoonlightControlPacket], [decodeMoonlightEvent]) over
 * a swappable [Transport] so the whole lifecycle unit-tests with a fake
 * transport and a controllable clock; production plugs in a UDP socket.
 *
 * The hot paths ([sendControllerState], [sendControllerTouch], [sendControllerMotion]
 * and the mouse sends) encode and seal in the sealer's reused buffers. A connected
 * send cannot be allocation-free: the cipher re-inits for every packet's IV, and ENet
 * keeps each reliable command, as sent, until the host acks it, so the pump thread's
 * retransmit has an immutable copy whatever the input thread sends next. Each
 * packet's own frame is that copy. A send dropped while not connected builds nothing.
 *
 * ONE LOCK OVER THE PROTOCOL STATE ONLY: [enet], [sealer], [opener], and [state].
 * Every socket I/O call ([Transport.send], [Transport.receive], [Transport.close])
 * runs strictly OUTSIDE [lock], so a stalled Wi-Fi send or quiet receive never blocks
 * any other thread.
 */
class MoonlightControlSession(
    rikey: ByteArray,
    private val enetConnectData: Int,
    private val transport: Transport,
    private val clock: MillisClock,
    enetRandom: () -> Int = EnetClient.DEFAULT_RANDOM,
    private val onEvent: (MoonlightEvent) -> Unit = {},
    private val useV2Iv: Boolean = false,
) : MoonlightTouchSink {
    /** The datagram plumbing under the session (a UDP socket in production). */
    interface Transport {
        fun send(datagram: ByteArray)

        /** Blocking receive; returns null on timeout. */
        fun receive(timeoutMs: Int): ByteArray?

        fun close()
    }

    enum class State { IDLE, CONNECTING, CONNECTED, CLOSED }

    @Volatile
    var state: State = State.IDLE
        private set

    private val enet = EnetClient(enetConnectData, clock, enetRandom)
    private val sealer = MoonlightHotSealer(rikey, useV2Iv = useV2Iv)
    private val opener = MoonlightControlPacket(rikey, useV2Iv = useV2Iv)

    /** Guards [enet], [sealer], [opener] and [state]; never held across transport I/O. */
    private val lock = Any()

    private var lastPingMs = 0L

    /** Why the ENet layer gave up, once it has. For the session log. */
    val disconnectReason: String? get() = synchronized(lock) { enet.disconnectReason }

    /** A one-line account of what the link did, for the session log. */
    fun linkStats(): String =
        synchronized(lock) {
            val stats = enet.stats
            "acks ${stats.acksSent}, retransmits ${stats.retransmits}, unknown commands ${stats.unknownCommands}"
        }

    fun roundTripMs(): Long? = synchronized(lock) { enet.roundTripMs }

    /**
     * Run the ENet handshake. Sends CONNECT, then pumps received datagrams until
     * VERIFY_CONNECT flips the client to CONNECTED or [handshakeTimeoutMs]
     * elapses. Returns true on success.
     */
    fun connect(handshakeTimeoutMs: Int = DEFAULT_HANDSHAKE_TIMEOUT_MS): Boolean {
        beginHandshake()
        pumpUntilHandshakeSettles(clock.nowMs() + handshakeTimeoutMs)
        return finishHandshake()
    }

    private fun beginHandshake() {
        val connectDatagram =
            synchronized(lock) {
                state = State.CONNECTING
                enet.connect()
            }
        transport.send(connectDatagram)
    }

    // A quiet poll still ticks, so a dropped connect request is retransmitted rather than waited
    // out until the deadline.
    private fun pumpUntilHandshakeSettles(deadline: Long) {
        while (clock.nowMs() < deadline && enetState() == EnetClient.State.CONNECTING) {
            val datagram = transport.receive(HANDSHAKE_POLL_MS)
            val outgoing =
                synchronized(lock) {
                    if (datagram == null) enet.tick() else enet.onDatagram(datagram)
                }
            for (i in outgoing.indices) transport.send(outgoing[i])
        }
    }

    private fun finishHandshake(): Boolean =
        synchronized(lock) {
            val connected = enet.state == EnetClient.State.CONNECTED
            state = if (connected) State.CONNECTED else State.CLOSED
            connected
        }

    private fun enetState(): EnetClient.State = synchronized(lock) { enet.state }

    /**
     * HOT PATH: seal and send the controller state on channel 0. Silently drops when
     * not connected so a dead session never blocks the input thread.
     */
    fun sendControllerState(
        controllerNumber: Int,
        activeMask: Int,
        buttons: Int,
        leftTrigger: Int,
        rightTrigger: Int,
        leftStickX: Int,
        leftStickY: Int,
        rightStickX: Int,
        rightStickY: Int,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                val sealed =
                    sealer.sealControllerMulti(
                        controllerNumber,
                        activeMask,
                        buttons,
                        leftTrigger,
                        rightTrigger,
                        leftStickX,
                        leftStickY,
                        rightStickX,
                        rightStickY,
                    )
                enet.sendReliable(sealed)
            } ?: return
        transport.send(datagram)
    }

    /** Announce a virtual controller with its emulated type and capabilities. */
    fun sendControllerArrival(
        controllerNumber: Int,
        emulatedType: Int,
        capabilities: Int,
        supportedButtons: Int,
    ) {
        val datagram =
            synchronized(lock) {
                buildControlPlaintextLocked(
                    controllerArrival(controllerNumber, emulatedType, capabilities, supportedButtons),
                )
            } ?: return
        transport.send(datagram)
    }

    /**
     * Plug [controllerNumber] back in as [emulatedType]. Both ENet commands are framed under one
     * hold of [lock] so no input frame lands between unplug and arrival, then both datagrams are
     * transmitted outside [lock].
     */
    fun sendControllerReplug(
        controllerNumber: Int,
        otherPadsMask: Int,
        emulatedType: Int,
        capabilities: Int,
        supportedButtons: Int,
    ) {
        var unplugDatagram: ByteArray? = null
        var arrivalDatagram: ByteArray? = null
        synchronized(lock) {
            if (state != State.CONNECTED) return
            unplugDatagram = enet.sendReliable(sealer.sealControllerMulti(controllerNumber, otherPadsMask, 0, 0, 0, 0, 0, 0, 0))
            arrivalDatagram =
                buildControlPlaintextLocked(
                    controllerArrival(controllerNumber, emulatedType, capabilities, supportedButtons),
                )
        }
        unplugDatagram?.let(transport::send)
        arrivalDatagram?.let(transport::send)
    }

    // The mouse sends run per touch frame, so they seal in the sealer's reused buffers like
    // the controller state rather than building a plaintext first.
    fun sendMouseMoveRel(
        deltaX: Int,
        deltaY: Int,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealMouseMoveRel(deltaX, deltaY))
            } ?: return
        transport.send(datagram)
    }

    fun sendMouseButton(
        down: Boolean,
        button: Int,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealMouseButton(down, button))
            } ?: return
        transport.send(datagram)
    }

    fun sendMouseScroll(amount: Int) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealMouseScroll(amount))
            } ?: return
        transport.send(datagram)
    }

    fun sendMouseMoveAbs(
        x: Int,
        y: Int,
        referenceWidth: Int,
        referenceHeight: Int,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealMouseMoveAbs(x, y, referenceWidth, referenceHeight))
            } ?: return
        transport.send(datagram)
    }

    fun sendMouseHScroll(amount: Int) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealMouseHScroll(amount))
            } ?: return
        transport.send(datagram)
    }

    fun sendKeyEvent(
        down: Boolean,
        virtualKeyCode: Int,
        modifiers: Int,
        flags: Int = 0,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealKeyEvent(down, virtualKeyCode, modifiers, flags))
            } ?: return
        transport.send(datagram)
    }

    fun sendUtf8Text(text: String) {
        val packets = utf8TextPackets(text)
        for (pkt in packets) {
            val datagram = synchronized(lock) { buildControlPlaintextLocked(pkt) } ?: return
            transport.send(datagram)
        }
    }

    fun sendTouchEvent(
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ) {
        val datagram =
            synchronized(lock) {
                buildControlPlaintextLocked(touchEvent(eventType, pointerId, x, y, pressureOrDistance))
            } ?: return
        transport.send(datagram)
    }

    fun sendPenEvent(
        eventType: Int,
        toolType: Int,
        penButtons: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ) {
        val datagram =
            synchronized(lock) {
                buildControlPlaintextLocked(penEvent(eventType, toolType, penButtons, x, y, pressureOrDistance))
            } ?: return
        transport.send(datagram)
    }

    fun sendRfi(
        firstLostFrame: Long,
        lastLostFrame: Long,
    ) {
        val datagram = synchronized(lock) { buildControlPlaintextLocked(requestRfi(firstLostFrame, lastLostFrame)) } ?: return
        transport.send(datagram)
    }

    fun sendIdrRequest() {
        val datagram = synchronized(lock) { buildControlPlaintextLocked(requestIdrFrame()) } ?: return
        transport.send(datagram)
    }

    // A touch event is per pad-touch frame too, so it seals in the sealer's reused buffers like the
    // mouse sends, and a dropped send, checked first, encodes nothing and spends no seq.
    override fun sendControllerTouch(
        controllerNumber: Int,
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressure: Float,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealControllerTouch(controllerNumber, eventType, pointerId, x, y, pressure))
            } ?: return
        transport.send(datagram)
    }

    fun sendControllerMotion(
        controllerNumber: Int,
        motionType: Int,
        x: Float,
        y: Float,
        z: Float,
    ) {
        val datagram =
            synchronized(lock) {
                if (state != State.CONNECTED) return
                enet.sendReliable(sealer.sealControllerMotion(controllerNumber, motionType, x, y, z))
            } ?: return
        transport.send(datagram)
    }

    fun sendControllerBattery(
        controllerNumber: Int,
        batteryState: Int,
        percentage: Int,
    ) {
        val datagram =
            synchronized(lock) {
                buildControlPlaintextLocked(
                    controllerBattery(controllerNumber, batteryState, percentage),
                )
            } ?: return
        transport.send(datagram)
    }

    /**
     * Pump the receive side once: read up to [budget] datagrams, feed the ENet
     * layer, decrypt delivered control payloads and dispatch decoded events.
     * Also emits a periodic ping when idle. Call this from the session's read
     * loop.
     */
    fun pump(budget: Int = RECEIVE_BUDGET) {
        val events = receiveUpTo(budget)
        tickAndObserveClose()
        // Dispatched outside the lock: a rumble sink is somebody else's code and must never be
        // able to hold up the input thread. Idle ticks allocate nothing when no events arrive.
        if (events != null) {
            for (i in events.indices) onEvent(events[i])
        }
    }

    private fun receiveUpTo(budget: Int): ArrayList<MoonlightEvent>? {
        var events: ArrayList<MoonlightEvent>? = null
        var handled = 0
        while (handled < budget) {
            val datagram = transport.receive(RECEIVE_POLL_MS) ?: break
            val outgoing =
                synchronized(lock) {
                    val out = enet.onDatagram(datagram)
                    if (enet.received.isNotEmpty()) {
                        val list = events ?: ArrayList<MoonlightEvent>().also { events = it }
                        drainEventsLocked(list)
                    }
                    out
                }
            for (i in outgoing.indices) transport.send(outgoing[i])
            handled += 1
        }
        return events
    }

    private fun tickAndObserveClose() {
        val tickOutgoing: List<ByteArray>
        val pingDatagram: ByteArray?
        synchronized(lock) {
            tickOutgoing = enet.tick()
            pingDatagram = buildPingIfDueLocked()
            val peerGaveUp = enet.state == EnetClient.State.DISCONNECTED && state == State.CONNECTED
            if (peerGaveUp) state = State.CLOSED
        }
        for (i in tickOutgoing.indices) transport.send(tickOutgoing[i])
        pingDatagram?.let(transport::send)
    }

    private fun drainEventsLocked(into: MutableList<MoonlightEvent>) {
        while (enet.received.isNotEmpty()) {
            val payload = enet.received.removeFirst()
            val plaintext = runCatching { opener.open(payload) }.getOrNull() ?: continue
            decodeMoonlightEvent(plaintext)?.let(into::add)
        }
    }

    /**
     * The protocol's own keepalive, independent of whether input is changing: a
     * host that hears nothing at this layer ends the session even while the ENet
     * layer underneath is healthy.
     */
    private fun buildPingIfDueLocked(): ByteArray? {
        val now = clock.nowMs()
        if (state == State.CONNECTED && now - lastPingMs >= PING_INTERVAL_MS) {
            lastPingMs = now
            return buildControlPlaintextLocked(periodicPing())
        }
        return null
    }

    private fun buildControlPlaintextLocked(plaintext: ByteArray): ByteArray? {
        if (state != State.CONNECTED) return null
        // Route every outbound packet through the sealer so the whole control
        // stream shares one seq, the one the host derives each packet's IV from.
        return enet.sendReliable(sealer.seal(plaintext))
    }

    /** Graceful teardown: TERMINATION then ENet disconnect, sent and closed outside [lock]. */
    fun stop() {
        var termDatagram: ByteArray? = null
        var disconnectDatagram: ByteArray? = null
        synchronized(lock) {
            if (state == State.CONNECTED) {
                termDatagram = runCatching { buildControlPlaintextLocked(termination()) }.getOrNull()
            }
            disconnectDatagram = runCatching { enet.disconnect() }.getOrNull()
            state = State.CLOSED
            bestEffort(sealer::close)
            bestEffort(opener::close)
        }
        termDatagram?.let { bestEffort { transport.send(it) } }
        disconnectDatagram?.let { bestEffort { transport.send(it) } }
        bestEffort { transport.close() }
    }

    private companion object {
        // Room for two CONNECT retransmits on a busy link. Giving up sooner ends in
        // a /cancel that burns the launch, so a blip reads as a host that refused.
        // The three clients wait the same five seconds.
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 5000
        const val HANDSHAKE_POLL_MS = 100
        const val RECEIVE_POLL_MS = 50
        const val RECEIVE_BUDGET = 16
        const val PING_INTERVAL_MS = 500
    }
}
