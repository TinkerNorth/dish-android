// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.MoonlightOutboundRing.Kind
import com.tinkernorth.dish.core.net.moonlight.enet.EnetClient
import com.tinkernorth.dish.core.net.moonlight.enet.MillisClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lock-free Moonlight control session driving the ENet handshake, reliable input/control sends,
 * and inbound rumble / trigger / motion / LED events over a swappable [Transport].
 *
 * ZERO `synchronized` BLOCKS:
 * - Hot input callers ([sendControllerState], [sendControllerTouch], [sendControllerMotion],
 *   mouse/keyboard/touch/pen sends) enqueue into a pre-allocated lock-free Vyukov MPSC ring
 *   ([MoonlightOutboundRing]) with zero locks and zero per-event allocations.
 * - When [enableAsyncPump] is active (live sessions), input callers only enqueue and invoke
 *   [Transport.wakeup], while the single-owner pump drains the ring, seals, and transmits on the
 *   socket — eliminating cross-thread lock contention and I/O stalls on input threads.
 * - When [enableAsyncPump] is not active (synchronous unit tests), callers drain immediately via
 *   a non-blocking [protocolOwner] handoff that releases ownership BEFORE every [Transport.send].
 * - Telemetry readers ([linkStats], [roundTripMs], [disconnectReason]) read wait-free volatile
 *   snapshots published after ENet mutations.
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
    /** The datagram plumbing under the session (a non-blocking UDP channel in production). */
    interface Transport {
        fun send(datagram: ByteArray)

        /** Blocking receive; returns null on timeout. */
        fun receive(timeoutMs: Int): ByteArray?

        /** Zero-copy receive into [dst]; returns bytes read (0 on timeout or wakeup). */
        fun receiveInto(
            dst: ByteArray,
            timeoutMs: Int,
        ): Int {
            val pkt = receive(timeoutMs) ?: return 0
            val len = minOf(pkt.size, dst.size)
            pkt.copyInto(dst, 0, 0, len)
            return len
        }

        /** Wakes a blocked [receiveInto] call when new outbound work is enqueued. */
        fun wakeup() = Unit

        fun close()
    }

    enum class State { IDLE, CONNECTING, CONNECTED, CLOSED }

    @Volatile
    var state: State = State.IDLE
        private set

    private val enet = EnetClient(enetConnectData, clock, enetRandom)
    private val sealer = MoonlightHotSealer(rikey, useV2Iv = useV2Iv)
    private val opener = MoonlightControlPacket(rikey, useV2Iv = useV2Iv)
    private val outbound = MoonlightOutboundRing()
    private val recvScratch = ByteArray(MAX_RECV_DATAGRAM)

    // Non-blocking ownership guard over `enet`/`sealer`/`opener`, NEVER held across transport I/O.
    private val protocolOwner = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val stoppedOnce = AtomicBoolean(false)

    @Volatile private var pumpOwned = false

    @Volatile private var cachedDisconnectReason: String? = null

    @Volatile private var cachedRoundTripMs = NO_RTT_SAMPLE

    @Volatile private var cachedAcksSent = 0

    @Volatile private var cachedRetransmits = 0

    @Volatile private var cachedUnknownCommands = 0

    private var lastPingMs = 0L

    /** Why the ENet layer gave up, once it has. For the session log. */
    val disconnectReason: String? get() = cachedDisconnectReason

    /** A one-line account of what the link did, for the session log. */
    fun linkStats(): String = "acks $cachedAcksSent, retransmits $cachedRetransmits, unknown commands $cachedUnknownCommands"

    fun roundTripMs(): Long? {
        val ms = cachedRoundTripMs
        return if (ms >= 0L) ms else null
    }

    /** Marks the session as owned by a dedicated [pump] loop so hot sends never touch the socket. */
    fun enableAsyncPump() {
        pumpOwned = true
        transport.wakeup()
    }

    /** Signals an active pump loop to exit promptly before [stop] completes teardown. */
    fun requestStop() {
        stopRequested.set(true)
        transport.wakeup()
    }

    /**
     * Run the ENet handshake. Sends CONNECT, then pumps received datagrams until
     * VERIFY_CONNECT flips the client to CONNECTED or [handshakeTimeoutMs]
     * elapses. Returns true on success.
     */
    fun connect(handshakeTimeoutMs: Int = DEFAULT_HANDSHAKE_TIMEOUT_MS): Boolean {
        val connectDatagram =
            withProtocolOwner {
                state = State.CONNECTING
                val pkt = enet.connect()
                publishSnapshots()
                pkt
            }
        transport.send(connectDatagram)
        pumpUntilHandshakeSettles(clock.nowMs() + handshakeTimeoutMs)
        return withProtocolOwner {
            val connected = enet.state == EnetClient.State.CONNECTED
            state = if (connected) State.CONNECTED else State.CLOSED
            publishSnapshots()
            connected
        }
    }

    private fun pumpUntilHandshakeSettles(deadline: Long) {
        while (clock.nowMs() < deadline && enetState() == EnetClient.State.CONNECTING) {
            val len = transport.receiveInto(recvScratch, HANDSHAKE_POLL_MS)
            val outgoing =
                withProtocolOwner {
                    val out = if (len <= 0) enet.tick() else enet.onDatagram(recvScratch, len)
                    publishSnapshots()
                    out
                }
            for (i in outgoing.indices) transport.send(outgoing[i])
        }
    }

    private fun enetState(): EnetClient.State = withProtocolOwner { enet.state }

    /**
     * HOT PATH: enqueue controller state lock-free and allocation-free. Silently drops when not
     * connected so a dead session never blocks the input thread.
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
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_STATE
        slot.i0 = controllerNumber
        slot.i1 = activeMask
        slot.i2 = buttons
        slot.i3 = leftTrigger
        slot.i4 = rightTrigger
        slot.i5 = leftStickX
        slot.i6 = leftStickY
        slot.i7 = rightStickX
        slot.i8 = rightStickY
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    /** Announce a virtual controller with its emulated type and capabilities. */
    fun sendControllerArrival(
        controllerNumber: Int,
        emulatedType: Int,
        capabilities: Int,
        supportedButtons: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_ARRIVAL
        slot.i0 = controllerNumber
        slot.i1 = emulatedType
        slot.i2 = capabilities
        slot.i3 = supportedButtons
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    /** Plug [controllerNumber] back in as [emulatedType] atomically as unplug + arrival. */
    fun sendControllerReplug(
        controllerNumber: Int,
        otherPadsMask: Int,
        emulatedType: Int,
        capabilities: Int,
        supportedButtons: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_REPLUG
        slot.i0 = controllerNumber
        slot.i1 = otherPadsMask
        slot.i2 = emulatedType
        slot.i3 = capabilities
        slot.i4 = supportedButtons
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendMouseMoveRel(
        deltaX: Int,
        deltaY: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.MOUSE_MOVE_REL
        slot.i0 = deltaX
        slot.i1 = deltaY
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendMouseButton(
        down: Boolean,
        button: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.MOUSE_BUTTON
        slot.flag = down
        slot.i0 = button
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendMouseScroll(amount: Int) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.MOUSE_SCROLL
        slot.i0 = amount
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendMouseMoveAbs(
        x: Int,
        y: Int,
        referenceWidth: Int,
        referenceHeight: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.MOUSE_MOVE_ABS
        slot.i0 = x
        slot.i1 = y
        slot.i2 = referenceWidth
        slot.i3 = referenceHeight
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendMouseHScroll(amount: Int) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.MOUSE_HSCROLL
        slot.i0 = amount
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendKeyEvent(
        down: Boolean,
        virtualKeyCode: Int,
        modifiers: Int,
        flags: Int = 0,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.KEY_EVENT
        slot.flag = down
        slot.i0 = virtualKeyCode
        slot.i1 = modifiers
        slot.i2 = flags
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendUtf8Text(text: String) {
        if (state != State.CONNECTED) return
        val packets = utf8TextPackets(text)
        for (i in packets.indices) {
            val slot = outbound.claimSlot() ?: return
            slot.kind = Kind.RAW_PLAINTEXT
            slot.payload = packets[i]
            outbound.publishSlot(slot)
            onOutboundPublished()
        }
    }

    fun sendTouchEvent(
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.TOUCH_EVENT
        slot.i0 = eventType
        slot.i1 = pointerId
        slot.f0 = x
        slot.f1 = y
        slot.f2 = pressureOrDistance
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendPenEvent(
        eventType: Int,
        toolType: Int,
        penButtons: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.PEN_EVENT
        slot.i0 = eventType
        slot.i1 = toolType
        slot.i2 = penButtons
        slot.f0 = x
        slot.f1 = y
        slot.f2 = pressureOrDistance
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendRfi(
        firstLostFrame: Long,
        lastLostFrame: Long,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.RFI
        slot.l0 = firstLostFrame
        slot.l1 = lastLostFrame
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendIdrRequest() {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.IDR
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    override fun sendControllerTouch(
        controllerNumber: Int,
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressure: Float,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_TOUCH
        slot.i0 = controllerNumber
        slot.i1 = eventType
        slot.i2 = pointerId
        slot.f0 = x
        slot.f1 = y
        slot.f2 = pressure
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendControllerMotion(
        controllerNumber: Int,
        motionType: Int,
        x: Float,
        y: Float,
        z: Float,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_MOTION
        slot.i0 = controllerNumber
        slot.i1 = motionType
        slot.f0 = x
        slot.f1 = y
        slot.f2 = z
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    fun sendControllerBattery(
        controllerNumber: Int,
        batteryState: Int,
        percentage: Int,
    ) {
        if (state != State.CONNECTED) return
        val slot = outbound.claimSlot() ?: return
        slot.kind = Kind.CONTROLLER_BATTERY
        slot.i0 = controllerNumber
        slot.i1 = batteryState
        slot.i2 = percentage
        outbound.publishSlot(slot)
        onOutboundPublished()
    }

    /**
     * Pump one control-plane cycle: drain lock-free outbound commands, receive up to [budget]
     * datagrams into reused scratch, run ENet timers/pings, and dispatch decoded host events.
     */
    fun pump(budget: Int = RECEIVE_BUDGET) {
        drainOutbound()
        val events = receiveUpTo(budget)
        drainOutbound()
        tickAndObserveClose()
        if (events != null) {
            for (i in events.indices) onEvent(events[i])
        }
    }

    private fun onOutboundPublished() {
        if (pumpOwned) {
            transport.wakeup()
        } else {
            drainOutbound()
        }
    }

    private fun drainOutbound() {
        while (!outbound.isEmpty()) {
            if (!drainOneOutbound()) return
        }
    }

    private fun drainOneOutbound(): Boolean {
        if (!protocolOwner.compareAndSet(false, true)) return false
        var first: ByteArray? = null
        var second: ByteArray? = null
        try {
            val slot = outbound.peekNext() ?: return false
            if (state == State.CONNECTED) {
                first = framePrimary(slot)
                second = frameSecondary(slot)
                publishSnapshots()
            }
            outbound.releaseNext(slot)
        } finally {
            protocolOwner.set(false)
        }
        first?.let(transport::send)
        second?.let(transport::send)
        return true
    }

    private fun framePrimary(slot: MoonlightOutboundRing.Slot): ByteArray? =
        if (slot.kind == Kind.CONTROLLER_REPLUG) {
            frameReliable(sealer.sealControllerMulti(slot.i0, slot.i1, 0, 0, 0, 0, 0, 0, 0))
        } else {
            frameSlot(slot)
        }

    private fun frameSecondary(slot: MoonlightOutboundRing.Slot): ByteArray? =
        if (slot.kind == Kind.CONTROLLER_REPLUG) {
            framePlaintext(controllerArrival(slot.i0, slot.i2, slot.i3, slot.i4))
        } else {
            null
        }

    private fun frameSlot(slot: MoonlightOutboundRing.Slot): ByteArray? =
        when (slot.kind) {
            Kind.CONTROLLER_STATE ->
                frameReliable(
                    sealer.sealControllerMulti(
                        slot.i0,
                        slot.i1,
                        slot.i2,
                        slot.i3,
                        slot.i4,
                        slot.i5,
                        slot.i6,
                        slot.i7,
                        slot.i8,
                    ),
                )
            Kind.CONTROLLER_ARRIVAL -> framePlaintext(controllerArrival(slot.i0, slot.i1, slot.i2, slot.i3))
            Kind.CONTROLLER_REPLUG -> null
            Kind.MOUSE_MOVE_REL -> frameReliable(sealer.sealMouseMoveRel(slot.i0, slot.i1))
            Kind.MOUSE_MOVE_ABS -> frameReliable(sealer.sealMouseMoveAbs(slot.i0, slot.i1, slot.i2, slot.i3))
            Kind.MOUSE_BUTTON -> frameReliable(sealer.sealMouseButton(slot.flag, slot.i0))
            Kind.MOUSE_SCROLL -> frameReliable(sealer.sealMouseScroll(slot.i0))
            Kind.MOUSE_HSCROLL -> frameReliable(sealer.sealMouseHScroll(slot.i0))
            Kind.KEY_EVENT -> frameReliable(sealer.sealKeyEvent(slot.flag, slot.i0, slot.i1, slot.i2))
            Kind.TOUCH_EVENT -> frameReliable(sealer.sealTouchEvent(slot.i0, slot.i1, slot.f0, slot.f1, slot.f2))
            Kind.PEN_EVENT -> frameReliable(sealer.sealPenEvent(slot.i0, slot.i1, slot.i2, slot.f0, slot.f1, slot.f2))
            Kind.CONTROLLER_TOUCH -> frameReliable(sealer.sealControllerTouch(slot.i0, slot.i1, slot.i2, slot.f0, slot.f1, slot.f2))
            Kind.CONTROLLER_MOTION -> frameReliable(sealer.sealControllerMotion(slot.i0, slot.i1, slot.f0, slot.f1, slot.f2))
            Kind.CONTROLLER_BATTERY -> framePlaintext(controllerBattery(slot.i0, slot.i1, slot.i2))
            Kind.RFI -> framePlaintext(requestRfi(slot.l0, slot.l1))
            Kind.IDR -> framePlaintext(requestIdrFrame())
            Kind.RAW_PLAINTEXT -> slot.payload?.let(::framePlaintext)
        }

    private fun receiveUpTo(budget: Int): ArrayList<MoonlightEvent>? {
        var events: ArrayList<MoonlightEvent>? = null
        var handled = 0
        while (handled < budget && !stopRequested.get()) {
            val len = transport.receiveInto(recvScratch, RECEIVE_POLL_MS)
            if (len <= 0) break
            val outgoing =
                withProtocolOwner {
                    val out = enet.onDatagram(recvScratch, len)
                    if (enet.received.isNotEmpty()) {
                        val list = events ?: ArrayList<MoonlightEvent>().also { events = it }
                        drainEvents(list)
                    }
                    publishSnapshots()
                    out
                }
            for (i in outgoing.indices) transport.send(outgoing[i])
            handled += 1
        }
        return events
    }

    private fun tickAndObserveClose() {
        var tickOutgoing: List<ByteArray> = emptyList()
        var pingDatagram: ByteArray? = null
        withProtocolOwner {
            tickOutgoing = enet.tick()
            pingDatagram = buildPingIfDue()
            val peerGaveUp = enet.state == EnetClient.State.DISCONNECTED && state == State.CONNECTED
            if (peerGaveUp) state = State.CLOSED
            publishSnapshots()
        }
        for (i in tickOutgoing.indices) transport.send(tickOutgoing[i])
        pingDatagram?.let(transport::send)
    }

    private fun drainEvents(into: MutableList<MoonlightEvent>) {
        while (enet.received.isNotEmpty()) {
            val payload = enet.received.removeFirst()
            val plaintext = runCatching { opener.open(payload) }.getOrNull() ?: continue
            decodeMoonlightEvent(plaintext)?.let(into::add)
        }
    }

    private fun buildPingIfDue(): ByteArray? {
        val now = clock.nowMs()
        if (state == State.CONNECTED && now - lastPingMs >= PING_INTERVAL_MS) {
            lastPingMs = now
            return framePlaintext(periodicPing())
        }
        return null
    }

    private fun frameReliable(sealed: ByteArray): ByteArray? = if (sealed.isEmpty()) null else enet.sendReliable(sealed)

    private fun framePlaintext(plaintext: ByteArray): ByteArray? {
        if (state != State.CONNECTED) return null
        return frameReliable(sealer.seal(plaintext))
    }

    private fun publishSnapshots() {
        cachedDisconnectReason = enet.disconnectReason
        cachedRoundTripMs = if (enet.hasSampledRtt) enet.sampledRoundTripMs else NO_RTT_SAMPLE
        cachedAcksSent = enet.acksSentCount
        cachedRetransmits = enet.retransmitsCount
        cachedUnknownCommands = enet.unknownCommandsCount
    }

    private inline fun <T> withProtocolOwner(block: () -> T): T {
        while (!protocolOwner.compareAndSet(false, true)) {
            Thread.yield()
        }
        return try {
            block()
        } finally {
            protocolOwner.set(false)
        }
    }

    /** Graceful teardown: TERMINATION then ENet disconnect, sent and closed outside protocol ownership. */
    fun stop() {
        stopRequested.set(true)
        transport.wakeup()
        if (!stoppedOnce.compareAndSet(false, true)) return
        var termDatagram: ByteArray? = null
        var disconnectDatagram: ByteArray? = null
        withProtocolOwner {
            if (state == State.CONNECTED) {
                termDatagram = runCatching { framePlaintext(termination()) }.getOrNull()
            }
            disconnectDatagram = runCatching { enet.disconnect() }.getOrNull()
            state = State.CLOSED
            publishSnapshots()
            bestEffort(sealer::close)
            bestEffort(opener::close)
        }
        termDatagram?.let { bestEffort { transport.send(it) } }
        disconnectDatagram?.let { bestEffort { transport.send(it) } }
        bestEffort { transport.close() }
    }

    private companion object {
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 5000
        const val HANDSHAKE_POLL_MS = 100
        const val RECEIVE_POLL_MS = 10
        const val RECEIVE_BUDGET = 16
        const val PING_INTERVAL_MS = 500
        const val MAX_RECV_DATAGRAM = 2048
        const val NO_RTT_SAMPLE = -1L
    }
}
