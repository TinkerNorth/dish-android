// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.net.moonlight.enet.EnetClient
import com.tinkernorth.dish.core.net.moonlight.enet.EnetProtocol
import com.tinkernorth.dish.core.net.moonlight.enet.MillisClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * Lock-free Moonlight control session driving the ENet handshake, direct calling-thread input sends
 * (`X-19`), reliable control messages, and inbound rumble / trigger / motion / LED events over a
 * swappable [Transport].
 *
 * ZERO `synchronized` BLOCKS:
 * - Hot input callers ([sendControllerState], [sendControllerTouch], [sendControllerMotion],
 *   mouse/keyboard/touch/pen/UTF-8 sends) enqueue into a pre-allocated lock-free 256-slot Vyukov
 *   MPSC ring ([MoonlightOutboundRing]) and immediately attempt [MoonlightTurnQueue.takeTurn]:
 *   - Uncontended: the calling thread directly seals into [MoonlightHotSealer.framedBuffer],
 *     queues into [EnetClient]'s zero-alloc reliable slab, and flushes one coalesced UDP datagram
 *     via [Transport.send] without waking or waiting on the pump thread.
 *   - Contended: the calling thread returns immediately with zero wait, zero allocations, and zero
 *     syscalls; the current turn holder re-checks the ring after releasing `taken` and drains the
 *     queued item (or wakes the pump thread once if the per-call budget of [MOST_PER_CALL] commands
 *     is reached with more work remaining).
 * - Cold / low-priority callers ([sendControllerArrival], [sendControllerReplug],
 *   [sendControllerBattery], [sendRfi], [sendIdrRequest]) defer to the pump thread when
 *   [enableAsyncPump] is active so low-priority threads never hold `taken` against real-time input
 *   threads.
 * - [pump] runs `transport.receiveInto`, inbound AES-GCM decryption (`sealer.open`), and `onEvent`
 *   callbacks strictly OUTSIDE `taken`, acquiring `taken` via `alone()` only for ENet state updates
 *   and due timer ticks.
 * - Telemetry readers ([linkStats], [roundTripMs], [disconnectReason]) read wait-free volatile
 *   snapshots published after ENet mutations.
 */
class MoonlightControlSession
    internal constructor(
        rikey: ByteArray,
        private val enetConnectData: Int,
        private val transport: Transport,
        private val clock: MillisClock,
        enetRandom: () -> Int,
        private val onEvent: (MoonlightEvent) -> Unit,
        useV2Iv: Boolean,
        aeadOverride: MoonlightHotSealer.ControlAead?,
        private val beforeFlushForTesting: (() -> Unit)?,
    ) : MoonlightTouchSink {
        constructor(
            rikey: ByteArray,
            enetConnectData: Int,
            transport: Transport,
            clock: MillisClock,
            enetRandom: () -> Int = EnetClient.DEFAULT_RANDOM,
            onEvent: (MoonlightEvent) -> Unit = {},
            useV2Iv: Boolean = false,
        ) : this(
            rikey = rikey,
            enetConnectData = enetConnectData,
            transport = transport,
            clock = clock,
            enetRandom = enetRandom,
            onEvent = onEvent,
            useV2Iv = useV2Iv,
            aeadOverride = null,
            beforeFlushForTesting = null,
        )

        /** The datagram plumbing under the session (a non-blocking UDP channel in production). */
        interface Transport {
            fun send(datagram: ByteArray)

            /** Zero-copy slice send; implementations that override this avoid per-send copies. */
            fun send(
                datagram: ByteArray,
                length: Int,
            ) {
                send(if (length == datagram.size) datagram else datagram.copyOf(length))
            }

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

            /** Wakes a blocked [receiveInto] call when overflow, deferred work, or stop arrives. */
            fun wakeup() = Unit

            fun close()
        }

        enum class State { IDLE, CONNECTING, CONNECTED, CLOSED }

        @Volatile
        var state: State = State.IDLE
            private set

        private val enet = EnetClient(enetConnectData, clock, enetRandom)
        private val sealer = MoonlightHotSealer(rikey, useV2Iv = useV2Iv, aeadOverride = aeadOverride)
        private val outbound = MoonlightOutboundRing()
        private val turnQueue = MoonlightTurnQueue(outbound)
        private val datagramSink = EnetClient.DatagramSink(transport::send)
        private val recvScratch = ByteArray(MAX_RECV_DATAGRAM)
        private val pendingRxPayloads = ArrayList<ByteArray>(RECEIVE_BUDGET)

        private val sessionEpoch = AtomicInteger(0)
        private val nextEpochGen = AtomicInteger(0)
        private val stopRequested = AtomicBoolean(false)
        private val stoppedOnce = AtomicBoolean(false)
        private val stopCompleted = CountDownLatch(1)
        private val activePumpCount = AtomicInteger(0)
        private val pumpThread = AtomicReference<Thread?>(null)
        private val overflowWakeups = AtomicLong(0L)
        private val directFlushes = AtomicLong(0L)

        @Volatile private var pumpOwned = false

        @Volatile private var cachedDisconnectReason: String? = null

        @Volatile private var cachedRoundTripMs = NO_RTT_SAMPLE

        @Volatile private var cachedAcksSent = 0

        @Volatile private var cachedRetransmits = 0

        @Volatile private var cachedUnknownCommands = 0

        @Volatile private var cachedSlabFallbacks = 0

        private var lastPingMs = 0L
        private var lastTickMs = Long.MIN_VALUE

        /** Why the ENet layer gave up, once it has. For the session log. */
        val disconnectReason: String? get() = cachedDisconnectReason

        internal val slabFallbackCount: Int get() = cachedSlabFallbacks
        internal val overflowWakeupCount: Long get() = overflowWakeups.get()
        internal val directFlushCount: Long get() = directFlushes.get()

        /** A one-line account of what the link did, for the session log. */
        fun linkStats(): String = "acks $cachedAcksSent, retransmits $cachedRetransmits, unknown commands $cachedUnknownCommands"

        fun roundTripMs(): Long? {
            val ms = cachedRoundTripMs
            return if (ms >= 0L) ms else null
        }

        /**
         * Marks the session as served by a background [pump] loop for RX, ENet timers, overflow
         * drain, and deferred cold commands. Hot input calls still send directly on the calling
         * thread via [MoonlightTurnQueue] with zero cross-thread hand-off on the uncontended path.
         */
        fun enableAsyncPump() {
            pumpOwned = true
            transport.wakeup()
        }

        /** Signals an active pump loop or in-flight handshake to exit promptly before [stop]. */
        fun requestStop() {
            stopRequested.set(true)
            sessionEpoch.set(0)
            transport.wakeup()
        }

        /**
         * Run the ENet handshake. Sends CONNECT, then pumps received datagrams until
         * VERIFY_CONNECT flips the client to CONNECTED or [handshakeTimeoutMs] elapses.
         * On any failure (invalid key, timeout, rejected reply, concurrent [stop], or transport
         * error), automatically cleans up buffers, key material, and transport FDs before returning
         * `false`.
         */
        fun connect(handshakeTimeoutMs: Int = DEFAULT_HANDSHAKE_TIMEOUT_MS): Boolean {
            if (!sealer.hasValidKey || stopRequested.get()) {
                cleanupFailedConnect()
                return false
            }
            val startResult = beginHandshake()
            if (startResult != HANDSHAKE_STARTED) {
                if (startResult == HANDSHAKE_FAILED) cleanupFailedConnect()
                return false
            }
            val settled = runCatching { pumpUntilHandshakeSettles(clock.nowMs() + handshakeTimeoutMs) }.isSuccess
            if (!settled) {
                cleanupFailedConnect()
                return false
            }
            return finalizeHandshake()
        }

        private fun beginHandshake(): Int {
            var outcome = HANDSHAKE_FAILED
            val sent =
                runCatching {
                    turnQueue.aloneExclusive {
                        if (state == State.CONNECTED || state == State.CONNECTING) {
                            outcome = HANDSHAKE_ALREADY_ACTIVE
                        } else if (!stopRequested.get() && sealer.hasValidKey && state == State.IDLE) {
                            state = State.CONNECTING
                            val pkt = enet.connect()
                            publishSnapshots()
                            datagramSink.send(pkt, pkt.size)
                            outcome = HANDSHAKE_STARTED
                        }
                    }
                }.isSuccess
            return if (sent) outcome else HANDSHAKE_FAILED
        }

        private fun finalizeHandshake(): Boolean {
            var connected = false
            turnQueue.aloneExclusive { ring ->
                connected =
                    !stopRequested.get() &&
                    sealer.hasValidKey &&
                    enet.state == EnetClient.State.CONNECTED
                if (connected) {
                    sessionEpoch.set(nextSessionEpoch())
                    state = State.CONNECTED
                    lastPingMs = clock.nowMs()
                } else {
                    state = State.CLOSED
                    sessionEpoch.set(0)
                    ring.wipeAllSlots()
                    enet.wipeBuffers()
                    sealer.closeOutbound()
                }
                publishSnapshots()
            }
            if (!connected) {
                bestEffort { transport.close() }
                bestEffort(sealer::close)
            }
            return connected
        }

        private fun cleanupFailedConnect() {
            turnQueue.aloneExclusive { ring ->
                state = State.CLOSED
                sessionEpoch.set(0)
                ring.wipeAllSlots()
                enet.wipeBuffers()
                sealer.closeOutbound()
                publishSnapshots()
            }
            bestEffort { transport.close() }
            bestEffort(sealer::close)
        }

        private fun pumpUntilHandshakeSettles(deadline: Long) {
            while (!stopRequested.get() && clock.nowMs() < deadline && isEnetConnecting()) {
                val len = transport.receiveInto(recvScratch, HANDSHAKE_POLL_MS)
                if (stopRequested.get()) return
                turnQueue.aloneExclusive {
                    if (stopRequested.get()) return@aloneExclusive
                    if (len <= 0) {
                        enet.tickInto(datagramSink)
                    } else {
                        val acks = enet.onDatagram(recvScratch, len)
                        sendDatagramList(acks)
                    }
                    publishSnapshots()
                }
            }
        }

        private fun isEnetConnecting(): Boolean {
            var connecting = false
            turnQueue.aloneExclusive {
                connecting = !stopRequested.get() && enet.state == EnetClient.State.CONNECTING
            }
            return connecting
        }

        /**
         * HOT PATH: enqueue controller state lock-free and send directly on the calling thread via
         * [MoonlightTurnQueue]. Silently drops when not connected so a dead session never blocks
         * the input thread.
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
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_STATE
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
            finishDirectSend()
        }

        /** Announce a virtual controller with its emulated type and capabilities (cold/deferred). */
        fun sendControllerArrival(
            controllerNumber: Int,
            emulatedType: Int,
            capabilities: Int,
            supportedButtons: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_ARRIVAL
            slot.i0 = controllerNumber
            slot.i1 = emulatedType
            slot.i2 = capabilities
            slot.i3 = supportedButtons
            outbound.publishSlot(slot)
            finishDeferredSend()
        }

        /** Plug [controllerNumber] back in as [emulatedType] atomically as unplug + arrival (cold/deferred). */
        fun sendControllerReplug(
            controllerNumber: Int,
            otherPadsMask: Int,
            emulatedType: Int,
            capabilities: Int,
            supportedButtons: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_REPLUG
            slot.i0 = controllerNumber
            slot.i1 = otherPadsMask
            slot.i2 = emulatedType
            slot.i3 = capabilities
            slot.i4 = supportedButtons
            outbound.publishSlot(slot)
            finishDeferredSend()
        }

        fun sendMouseMoveRel(
            deltaX: Int,
            deltaY: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_MOUSE_MOVE_REL
            slot.i0 = deltaX
            slot.i1 = deltaY
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendMouseButton(
            down: Boolean,
            button: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_MOUSE_BUTTON
            slot.flag = down
            slot.i0 = button
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendMouseScroll(amount: Int) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_MOUSE_SCROLL
            slot.i0 = amount
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendMouseMoveAbs(
            x: Int,
            y: Int,
            referenceWidth: Int,
            referenceHeight: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_MOUSE_MOVE_ABS
            slot.i0 = x
            slot.i1 = y
            slot.i2 = referenceWidth
            slot.i3 = referenceHeight
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendMouseHScroll(amount: Int) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_MOUSE_HSCROLL
            slot.i0 = amount
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendKeyEvent(
            down: Boolean,
            virtualKeyCode: Int,
            modifiers: Int,
            flags: Int = 0,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_KEY_EVENT
            slot.flag = down
            slot.i0 = virtualKeyCode
            slot.i1 = modifiers
            slot.i2 = flags
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendUtf8Text(text: String) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val packets = utf8TextPackets(text)
            for (i in packets.indices) {
                val slot = outbound.claimSlot() ?: return
                slot.sessionEpoch = epoch
                slot.kind = MoonlightOutboundRing.KIND_RAW_PLAINTEXT
                slot.payload = packets[i]
                outbound.publishSlot(slot)
                finishDirectSend()
            }
        }

        fun sendTouchEvent(
            eventType: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            pressureOrDistance: Float,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_TOUCH_EVENT
            slot.i0 = eventType
            slot.i1 = pointerId
            slot.f0 = x
            slot.f1 = y
            slot.f2 = pressureOrDistance
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendPenEvent(
            eventType: Int,
            toolType: Int,
            penButtons: Int,
            x: Float,
            y: Float,
            pressureOrDistance: Float,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_PEN_EVENT
            slot.i0 = eventType
            slot.i1 = toolType
            slot.i2 = penButtons
            slot.f0 = x
            slot.f1 = y
            slot.f2 = pressureOrDistance
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendRfi(
            firstLostFrame: Long,
            lastLostFrame: Long,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_RFI
            slot.l0 = firstLostFrame
            slot.l1 = lastLostFrame
            outbound.publishSlot(slot)
            finishDeferredSend()
        }

        fun sendIdrRequest() {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_IDR
            outbound.publishSlot(slot)
            finishDeferredSend()
        }

        override fun sendControllerTouch(
            controllerNumber: Int,
            eventType: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            pressure: Float,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_TOUCH
            slot.i0 = controllerNumber
            slot.i1 = eventType
            slot.i2 = pointerId
            slot.f0 = x
            slot.f1 = y
            slot.f2 = pressure
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendControllerMotion(
            controllerNumber: Int,
            motionType: Int,
            x: Float,
            y: Float,
            z: Float,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_MOTION
            slot.i0 = controllerNumber
            slot.i1 = motionType
            slot.f0 = x
            slot.f1 = y
            slot.f2 = z
            outbound.publishSlot(slot)
            finishDirectSend()
        }

        fun sendControllerBattery(
            controllerNumber: Int,
            batteryState: Int,
            percentage: Int,
        ) {
            val epoch = admitConnectedEpoch()
            if (epoch == 0) return
            val slot = outbound.claimSlot() ?: return
            slot.sessionEpoch = epoch
            slot.kind = MoonlightOutboundRing.KIND_CONTROLLER_BATTERY
            slot.i0 = controllerNumber
            slot.i1 = batteryState
            slot.i2 = percentage
            outbound.publishSlot(slot)
            finishDeferredSend()
        }

        /**
         * Pump one control-plane cycle: drain any pending overflow/deferred outbound commands,
         * receive up to [budget] datagrams outside `taken` (first receive waits up to
         * [RECEIVE_POLL_MS], subsequent burst reads are non-blocking), run ENet timers/pings under
         * `alone()`, and decrypt/dispatch decoded host events strictly outside `taken`.
         */
        fun pump(budget: Int = RECEIVE_BUDGET) {
            if (stopRequested.get()) return
            activePumpCount.incrementAndGet()
            val previousThread = pumpThread.getAndSet(Thread.currentThread())
            try {
                drainPumpOutbound()
                if (stopRequested.get()) return
                val rawPayloads = receiveUpTo(budget)
                if (!stopRequested.get()) {
                    drainPumpOutbound()
                    tickAndObserveClose()
                }
                if (rawPayloads != null) {
                    decryptAndDispatch(rawPayloads)
                }
            } finally {
                pumpThread.set(previousThread)
                activePumpCount.decrementAndGet()
            }
        }

        private fun admitConnectedEpoch(): Int {
            if (stopRequested.get()) return 0
            val epoch = sessionEpoch.get()
            return if (epoch != 0 && state == State.CONNECTED) epoch else 0
        }

        private fun nextSessionEpoch(): Int {
            while (true) {
                val next = nextEpochGen.incrementAndGet()
                if (next != 0) return next
            }
        }

        private fun finishDirectSend() {
            val drained = turnQueue.takeTurn(MOST_PER_CALL, ::consumeSlot, ::flushOutbound)
            if (!drained) {
                if (pumpOwned) {
                    overflowWakeups.incrementAndGet()
                    transport.wakeup()
                } else {
                    drainRemainingSync()
                }
            }
        }

        private fun finishDeferredSend() {
            if (pumpOwned) {
                transport.wakeup()
            } else {
                drainRemainingSync()
            }
        }

        private fun drainPumpOutbound() {
            while (!stopRequested.get() && !outbound.isEmpty()) {
                val drained = turnQueue.takeTurn(MOST_PER_CALL, ::consumeSlot, ::flushOutbound)
                if (drained) return
            }
        }

        private fun drainRemainingSync() {
            while (!stopRequested.get() && !outbound.isEmpty()) {
                val drained = turnQueue.takeTurn(MOST_PER_CALL, ::consumeSlot, ::flushOutbound)
                if (drained) return
            }
        }

        // Runs strictly under `TurnQueue`'s exclusive `taken` token.
        private fun consumeSlot(slot: MoonlightOutboundRing.Slot): Int {
            val weight = if (slot.kind == MoonlightOutboundRing.KIND_CONTROLLER_REPLUG) REPLUG_WEIGHT else 1
            val current = sessionEpoch.get()
            val sessionActive = current != 0 && slot.sessionEpoch == current
            if (!sessionActive || stopRequested.get() || state != State.CONNECTED) {
                return weight
            }
            when (slot.kind) {
                MoonlightOutboundRing.KIND_CONTROLLER_REPLUG -> queueReplugSlot(slot)
                MoonlightOutboundRing.KIND_CONTROLLER_ARRIVAL ->
                    queuePlaintextBytes(controllerArrival(slot.i0, slot.i1, slot.i2, slot.i3))
                MoonlightOutboundRing.KIND_CONTROLLER_BATTERY ->
                    queuePlaintextBytes(controllerBattery(slot.i0, slot.i1, slot.i2))
                MoonlightOutboundRing.KIND_RFI -> queuePlaintextBytes(requestRfi(slot.l0, slot.l1))
                MoonlightOutboundRing.KIND_IDR -> queuePlaintextBytes(requestIdrFrame())
                MoonlightOutboundRing.KIND_RAW_PLAINTEXT -> slot.payload?.let(::queuePlaintextBytes)
                else -> {
                    val framedLen = sealer.sealHotSlotIntoFramed(slot)
                    if (framedLen > 0) {
                        val queued = enet.queueReliable(sealer.framedBuffer, 0, framedLen, datagramSink)
                        if (!queued) return weight
                    }
                }
            }
            return weight
        }

        private fun queueReplugSlot(slot: MoonlightOutboundRing.Slot) {
            enet.reserveFlushRoom(REPLUG_PAIR_WIRE_BYTES, datagramSink)
            val unplugLen = sealer.sealUnplugMultiIntoFramed(slot.i0, slot.i1)
            if (unplugLen <= 0) return
            val firstQueued = enet.queueReliable(sealer.framedBuffer, 0, unplugLen, datagramSink)
            if (!firstQueued) return
            queuePlaintextBytes(controllerArrival(slot.i0, slot.i2, slot.i3, slot.i4))
        }

        private fun queuePlaintextBytes(plaintext: ByteArray) {
            val framedLen = sealer.sealSmallPlaintextIntoFramed(plaintext)
            if (framedLen > 0) {
                val queued = enet.queueReliable(sealer.framedBuffer, 0, framedLen, datagramSink)
                if (!queued) return
                return
            }
            val sealed = sealer.seal(plaintext)
            if (sealed.isNotEmpty()) {
                val queued = enet.queueReliable(sealed, 0, sealed.size, datagramSink)
                if (!queued) return
            }
        }

        // Runs strictly under `TurnQueue`'s exclusive `taken` token once per turn that consumed items.
        private fun flushOutbound() {
            beforeFlushForTesting?.invoke()
            directFlushes.incrementAndGet()
            enet.flushPending(datagramSink)
            publishSnapshots()
        }

        private fun receiveUpTo(budget: Int): ArrayList<ByteArray>? {
            var collected: ArrayList<ByteArray>? = null
            var handled = 0
            while (handled < budget && !stopRequested.get()) {
                val timeoutMs = if (handled == 0) RECEIVE_POLL_MS else 0
                val len = transport.receiveInto(recvScratch, timeoutMs)
                if (len <= 0 || stopRequested.get()) break
                applyInboundDatagram(len)
                if (pendingRxPayloads.isNotEmpty()) {
                    val dst = collected ?: ArrayList<ByteArray>(pendingRxPayloads.size).also { collected = it }
                    for (i in pendingRxPayloads.indices) dst.add(pendingRxPayloads[i])
                    pendingRxPayloads.clear()
                }
                handled += 1
            }
            return collected
        }

        private fun applyInboundDatagram(len: Int) {
            pendingRxPayloads.clear()
            val drained =
                turnQueue.alone(
                    change = { ring ->
                        if (stopRequested.get()) return@alone
                        val acks = enet.onDatagram(recvScratch, len)
                        sendDatagramList(acks)
                        while (enet.received.isNotEmpty()) {
                            pendingRxPayloads.add(enet.received.removeFirst())
                        }
                        if (enet.state == EnetClient.State.DISCONNECTED && state == State.CONNECTED) {
                            state = State.CLOSED
                            sessionEpoch.set(0)
                            ring.discardAll()
                        }
                        publishSnapshots()
                    },
                    most = MOST_PER_CALL,
                    takeOut = ::consumeSlot,
                    finish = ::flushOutbound,
                )
            if (!drained) {
                overflowWakeups.incrementAndGet()
                transport.wakeup()
            }
        }

        private fun decryptAndDispatch(rawPayloads: ArrayList<ByteArray>) {
            for (i in rawPayloads.indices) {
                if (stopRequested.get()) return
                val payload = rawPayloads[i]
                val plaintext = runCatching { sealer.open(payload) }.getOrNull() ?: continue
                val event = decodeMoonlightEvent(plaintext) ?: continue
                if (stopRequested.get()) return
                onEvent(event)
            }
        }

        private fun tickAndObserveClose() {
            if (state != State.CONNECTED || stopRequested.get()) return
            val now = clock.nowMs()
            if (now == lastTickMs) return
            lastTickMs = now
            val drained =
                turnQueue.alone(
                    change = { ring ->
                        if (stopRequested.get() || state != State.CONNECTED) return@alone
                        enet.tickInto(datagramSink)
                        maybeSendPeriodicPing()
                        val peerGaveUp = enet.state == EnetClient.State.DISCONNECTED && state == State.CONNECTED
                        if (peerGaveUp) {
                            state = State.CLOSED
                            sessionEpoch.set(0)
                            ring.discardAll()
                        }
                        publishSnapshots()
                    },
                    most = MOST_PER_CALL,
                    takeOut = ::consumeSlot,
                    finish = ::flushOutbound,
                )
            if (!drained) {
                overflowWakeups.incrementAndGet()
                transport.wakeup()
            }
        }

        private fun maybeSendPeriodicPing() {
            val now = clock.nowMs()
            if (state != State.CONNECTED || enet.state != EnetClient.State.CONNECTED) return
            if (now - lastPingMs < PING_INTERVAL_MS) return
            lastPingMs = now
            queuePlaintextBytes(periodicPing())
            enet.flushPending(datagramSink)
        }

        private fun sendDatagramList(datagrams: List<ByteArray>) {
            for (i in datagrams.indices) {
                val pkt = datagrams[i]
                datagramSink.send(pkt, pkt.size)
            }
        }

        private fun publishSnapshots() {
            cachedDisconnectReason = enet.disconnectReason
            cachedRoundTripMs = if (enet.hasSampledRtt) enet.sampledRoundTripMs else NO_RTT_SAMPLE
            cachedAcksSent = enet.acksSentCount
            cachedRetransmits = enet.retransmitsCount
            cachedUnknownCommands = enet.unknownCommandsCount
            cachedSlabFallbacks = enet.slabFallbackCount
        }

        /**
         * Graceful teardown: closes admission, wakes any blocked receive/connect, serializes
         * TERMINATION + ENet DISCONNECT under `taken`, closes transport, waits out any active
         * [pump] call (without self-deadlocking if called re-entrantly from `onEvent`), and wipes
         * all buffers and key material. Idempotent and safe to call concurrently from any thread.
         */
        fun stop() {
            stopRequested.set(true)
            sessionEpoch.set(0)
            transport.wakeup()
            if (!stoppedOnce.compareAndSet(false, true)) {
                if (Thread.currentThread() !== pumpThread.get()) {
                    bestEffort { stopCompleted.await(STOP_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                }
                return
            }
            try {
                teardownUnderTurn()
                bestEffort { transport.close() }
                awaitPumpExitIfOffPumpThread()
                bestEffort(sealer::close)
            } finally {
                stopCompleted.countDown()
            }
        }

        private fun teardownUnderTurn() {
            turnQueue.aloneExclusive { ring ->
                val wasConnected = state == State.CONNECTED && enet.state == EnetClient.State.CONNECTED
                state = State.CLOSED
                sessionEpoch.set(0)
                if (wasConnected && sealer.hasValidKey) {
                    bestEffort {
                        enet.flushPending(datagramSink)
                        queuePlaintextBytes(termination())
                        enet.flushPending(datagramSink)
                    }
                }
                ring.wipeAllSlots()
                bestEffort {
                    enet.disconnect()?.let { pkt -> datagramSink.send(pkt, pkt.size) }
                }
                publishSnapshots()
                enet.wipeBuffers()
                sealer.closeOutbound()
            }
        }

        private fun awaitPumpExitIfOffPumpThread() {
            if (Thread.currentThread() === pumpThread.get()) return
            val deadlineNs = System.nanoTime() + STOP_JOIN_TIMEOUT_MS * NS_PER_MS
            while (activePumpCount.get() > 0 && System.nanoTime() < deadlineNs) {
                transport.wakeup()
                LockSupport.parkNanos(PUMP_JOIN_POLL_NS)
            }
        }

        internal companion object {
            const val MOST_PER_CALL = 8
            private const val REPLUG_WEIGHT = 2
            private const val REPLUG_PAIR_WIRE_BYTES =
                EnetProtocol.SEND_RELIABLE_HEADER_LEN * 2 +
                    (CONTROLLER_MULTI_LEN + 24) +
                    (CONTROLLER_ARRIVAL_LEN + 24)
            private const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 5000
            private const val HANDSHAKE_FAILED = 0
            private const val HANDSHAKE_STARTED = 1
            private const val HANDSHAKE_ALREADY_ACTIVE = 2
            private const val HANDSHAKE_POLL_MS = 100
            private const val RECEIVE_POLL_MS = 10
            private const val RECEIVE_BUDGET = 16
            private const val PING_INTERVAL_MS = 500
            private const val MAX_RECV_DATAGRAM = 2048
            private const val NO_RTT_SAMPLE = -1L
            private const val STOP_JOIN_TIMEOUT_MS = 1_000L
            private const val PUMP_JOIN_POLL_NS = 100_000L
            private const val NS_PER_MS = 1_000_000L
        }
    }
