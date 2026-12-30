// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Context
import android.graphics.ImageFormat
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.hexToBytes
import com.tinkernorth.dish.source.screen.NativeScreenViewers
import com.tinkernorth.dish.source.screen.ScreenViewer
import com.tinkernorth.dish.source.screen.ViewerOffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * The whole native viewer on a device: a picture the platform encodes where it can, sent over loopback through
 * the real media lane, decoded by the platform's decoder and read back off the surface it was shown
 * on. Only the PC is a stand-in.
 */
@RunWith(AndroidJUnit4::class)
class ScreenViewerIntegrationTest {
    private val pairingKey = ByteArray(32) { it.toByte() }
    private val salt = ByteArray(16) { (it * 7).toByte() }
    private val viewers = NativeScreenViewers()
    private lateinit var viewer: ScreenViewer
    private var host: FakeScreenHost? = null

    @Before
    fun setUp() {
        assertTrue("the network never opened", eventually(::isTheNetworkOpen))
        viewer = checkNotNull(viewers.bind()) { "no socket for a viewer" }
    }

    @After
    fun tearDown() {
        if (::viewer.isInitialized) viewer.close()
        host?.close()
    }

    @Test
    fun aMovingPictureArrivesWholeOverALossyPath() {
        val host = openPicture(loss = 0.05, id = 41)
        ShownPictures().use { shown ->
            movingPicture().use { picture ->
                viewer.setSurface(shown.surface)
                stream(host, picture, FRAMES)
                settle(host, picture)
                assertNothingIsReordered(picture)
            }
            val status = viewer.status()
            val path = "${host.newestFrame} frames, ${host.datagramsLost} datagrams lost, ${host.reports.size} reports"
            val told = "$status, $path, $chainsBroken new starts, $stills frames of the still picture, ${shown.count} images"
            Log.i("ScreenViewerTest", told)
            assertTrue("the path lost nothing: $told", host.datagramsLost > 0)
            assertEquals(told, ViewerPhase.STREAMING, status.phase)
            assertTrue("the last change never left the decoder: $told", host.reports.last().ackFrame >= lastChange)
            // The PC starts again only when the path lost a frame's repair as well.
            assertEquals("started again although the repair arrived: $told", 0, chainsBrokenForNothing)
            assertEquals("a keyframe was asked for: $told", 0, keyframesAsked)
            if (chainsBroken == 0) assertEquals("a frame was given up: $told", 0L, status.numbers.framesLost)
            assertThePictureWasShown(host, status, shown, told)
            assertTrue("no probe was answered", host.probesAnswered > 0)
            assertTrue("parity or repair filled no gap: $told", status.numbers.framesRepaired > 0)
            assertNotNull(told, status.numbers.roundTripUs)
            assertNotNull(told, status.numbers.latencyUs)
            assertNotNull(told, status.decoderName)
            val last = host.reports.last()
            assertTrue("the reports hide the loss: $told", last.receivedPackets < last.highestPacket + 1)
        }
    }

    // The stream offers a frame far more often than any software decoder takes one of this size. What
    // is held is where the PC keeps the picture once it has been told BEHIND. One frame may be older
    // than that wherever the machine stood still, so nearly all of them count and not the worst.
    @Test
    fun aDecoderSlowerThanTheStreamShowsPicturesThatStayAFewDecodesOld() {
        val frames = movingPicture(LARGE_WIDTH, LARGE_HEIGHT).use(::largeFrames)
        val video = StreamVideo(VideoCodec.H264, LARGE_WIDTH, LARGE_HEIGHT, MovingPicture.FPS)
        val host = openPicture(loss = 0.0, id = 46, video = video)
        ShownPictures(LARGE_WIDTH, LARGE_HEIGHT).use { shown ->
            viewer.setSurface(shown.surface)
            val decodesOld = sendAllAsFastAsThePaceAllows(host, frames).sorted()
            val status = viewer.status()
            val behind = host.reports.count { it.isBehind }
            val told = "$status, behind in $behind of ${host.reports.size} reports, $keyframesAsked new starts"
            Log.i("ScreenViewerTest", "$told, frames by how many decodes old ${decodesOld.groupingBy { it }.eachCount()}")
            assertTrue("the decoder kept up, so this showed nothing: $told", decodesOld.size >= LARGE_FRAMES / 2)
            val usual = decodesOld[decodesOld.size / 2]
            val nearlyAll = decodesOld[decodesOld.size * 9 / 10]
            assertTrue("pictures were usually $usual decodes old: $told", usual <= USUAL_DECODES_OLD)
            assertTrue("one picture in ten was over $nearlyAll decodes old: $told", nearlyAll <= MOST_DECODES_OLD)
            if (keyframesAsked == 0) assertEquals("a frame was given up: $told", 0L, status.numbers.framesLost)
        }
    }

    // A 3 Mbit/s path for ten seconds cannot carry a 6 Mbit/s stream without queueing: the viewer
    // reports late datagrams at once, the host holds while its own queue drains (sending IDLE
    // meanwhile), and on-time pictures return within a second once the path clears.
    @Test
    fun aPathAtThreeMegabitsForTenSecondsShowsOnTimePicturesWithinASecond() {
        val host = openPicture(loss = 0.0, id = 48)
        val pace = HostPace(US_PER_SECOND / MovingPicture.FPS).also { host.pace = it }
        ShownPictures().use { shown ->
            movingPicture().use { picture ->
                viewer.setSurface(shown.surface)
                // Warm up at full speed so the path baseline is known.
                streamPadded(host, picture, pace, 30, minFrameBytes = SLOW_PATH_FRAME_BYTES)
                val beforeSlow = shown.count
                streamOnSlowPath(host, picture, pace)
                val holds = pace.pathHolds
                val shownDuringSlow = shown.count - beforeSlow
                val onTimeWithinOneSecond = recoverWithinOneSecond(host, picture, pace)
                val status = viewer.status()
                val told = "$status, holds=$holds, shownDuringSlow=$shownDuringSlow, latenessUs=${pace.latenessUs}"
                Log.i("ScreenViewerTest", told)
                assertTrue("the slow path never triggered a hold: $told", holds > 0)
                assertTrue("no pictures were shown during the slow path: $told", shownDuringSlow > 0)
                assertTrue("on-time pictures did not return within 1 s: $told", onTimeWithinOneSecond)
                assertEquals(told, ViewerPhase.STREAMING, status.phase)
            }
        }
    }

    private fun streamOnSlowPath(
        host: FakeScreenHost,
        picture: MovingPicture,
        pace: HostPace,
    ) {
        host.bitsPerSecond = SLOW_PATH_BPS
        val slowUntilUs = host.nowUs() + SLOW_PATH_DURATION_US
        while (host.nowUs() < slowUntilUs) {
            waitUntilDue(host, pace)
            sendNextPadded(host, picture, minFrameBytes = SLOW_PATH_FRAME_BYTES)
            assertEquals("viewer stalled during slow path", ViewerPhase.STREAMING, viewer.status().phase)
        }
        host.bitsPerSecond = 0L
    }

    private fun recoverWithinOneSecond(
        host: FakeScreenHost,
        picture: MovingPicture,
        pace: HostPace,
    ): Boolean {
        val recoveryStartUs = host.nowUs()
        val ackBeforeRecovery = host.reports.last().ackFrame
        while (host.nowUs() - recoveryStartUs <= RECOVERY_LIMIT_US) {
            waitUntilDue(host, pace)
            sendNextPadded(host, picture, minFrameBytes = SLOW_PATH_FRAME_BYTES)
            val ack = host.reports.lastOrNull()?.ackFrame ?: 0
            if (ack > ackBeforeRecovery && !pace.isPathHeld && pace.latenessUs <= ON_TIME_US) return true
        }
        return false
    }

    private fun streamPadded(
        host: FakeScreenHost,
        picture: MovingPicture,
        pace: HostPace,
        frames: Int,
        minFrameBytes: Int,
    ) {
        repeat(frames) {
            waitUntilDue(host, pace)
            sendNextPadded(host, picture, minFrameBytes)
        }
    }

    private fun sendNextPadded(
        host: FakeScreenHost,
        picture: MovingPicture,
        minFrameBytes: Int,
    ) {
        if (needsKeyframe(host) && SystemClock.uptimeMillis() - keyframeAskedAt >= KEYFRAME_APART_MS) {
            keyframeAskedAt = SystemClock.uptimeMillis()
            if (host.isKeyframeAsked) keyframesAsked++ else chainsBroken++
            picture.startAgain()
        }
        picture.next(changes = true).forEach { frame ->
            host.frame(withH264Filler(frame.bytes, minFrameBytes), frame.isKeyframe)
        }
        lastChange = host.newestFrame
    }

    // Standard H.264 Annex B Filler Data NAL (nal_unit_type = 12): keeps frames above 3 Mbit/s even
    // when the encoder compresses simple bar motion tightly, without changing the decoded picture.
    private fun withH264Filler(
        bytes: ByteArray,
        minBytes: Int,
    ): ByteArray {
        val extra = minBytes - bytes.size
        if (extra <= FILLER_OVERHEAD_BYTES) return bytes
        val out = bytes.copyOf(minBytes)
        val at = bytes.size
        out[at] = 0
        out[at + 1] = 0
        out[at + 2] = 0
        out[at + 3] = 1
        out[at + 4] = 0x0C
        for (i in at + 5 until minBytes - 1) out[i] = 0xFF.toByte()
        out[minBytes - 1] = 0x80.toByte()
        return out
    }

    // Few enough for a busy machine's encoder, and shown over and over.
    private fun largeFrames(picture: MovingPicture): List<MovingPicture.Encoded> {
        val frames = mutableListOf<MovingPicture.Encoded>()
        val isRecorded =
            eventually {
                frames += picture.next()
                frames.size >= RECORDED_FRAMES
            }
        assertTrue("the encoder gave only ${frames.size} frames", isRecorded)
        return frames
    }

    // How many pictures the decoder still had to return when each frame was ordered, as the PC knew
    // it, from the first time it heard BEHIND. An overloaded machine's decoder may fail and need the
    // keyframe once more.
    private fun sendAllAsFastAsThePaceAllows(
        host: FakeScreenHost,
        frames: List<MovingPicture.Encoded>,
    ): List<Int> {
        assertTrue("the viewer never reported", eventually { host.listenFor(5).let { host.reports.isNotEmpty() } })
        val decodesOld = mutableListOf<Int>()
        val fast = HostPace(FASTEST_INTERVAL_US).also { host.pace = it }
        var next = 0
        repeat(LARGE_FRAMES) { sent ->
            if (sent == FRAMES_AT_A_START) waitForTheFirstPicture(host, fast)
            waitUntilDue(host, fast)
            if (host.isKeyframeAsked) {
                keyframesAsked++
                next = 0
            }
            val frame = frames[next++ % frames.size]
            host.frame(frame.bytes, frame.isKeyframe)
            if (!fast.isStarting && host.reports.any { it.isBehind }) decodesOld += host.newestFrame - host.reports.last().ackFrame
        }
        return decodesOld
    }

    // The viewer has room for the frames of a start, but not for every one the PC may add to them while
    // a busy machine's decoder is still at its first picture.
    private fun waitForTheFirstPicture(
        host: FakeScreenHost,
        pace: HostPace,
    ) {
        val hasStarted = eventually { host.listenFor(5).let { !pace.isStarting || host.isKeyframeAsked } }
        assertTrue("the decoder never showed its first picture: ${viewer.status()}", hasStarted)
    }

    @Test
    fun aStreamIsOpenedOnceAndOnlyByTheViewerItWasMadeFor() {
        val host = hostFor(47, MediaCipher.CHACHA20_POLY1305, 0.0)
        val stream = offered(host, 47, MediaCipher.CHACHA20_POLY1305).copy(hasSound = true)
        val another = stream.copy(viewerTag = "0".repeat(stream.viewerTag.length))

        assertFalse(viewer.open(ViewerOffer("127.0.0.1", pairingKey, another, "")))
        assertTrue(viewer.open(ViewerOffer("127.0.0.1", pairingKey, stream, "")))
        assertFalse(viewer.open(ViewerOffer("127.0.0.1", pairingKey, stream, "")))
    }

    @Test
    fun aSurfaceThatGoesAndAnotherThatComesLoseOnlyThePictureBetween() {
        val host = openPicture(loss = 0.0, id = 42)
        movingPicture().use { picture ->
            ShownPictures().use { first ->
                viewer.setSurface(first.surface)
                stream(host, picture, 30)
                assertTrue("nothing on the first surface", first.count > 0)
                viewer.setSurface(null)
            }
            stream(host, picture, 10)
            assertFalse("a viewer with no surface asked for a keyframe", host.reports.last().needsKeyframe)
            ShownPictures().use { second ->
                viewer.setSurface(second.surface)
                stream(host, picture, 60)
                settle(host, picture)
                assertTrue("nothing on the second surface: ${viewer.status()}", second.count > 0)
                assertEquals(ViewerPhase.STREAMING, viewer.status().phase)
                assertTrue("a decoder that shows asks for nothing", !host.reports.last().needsKeyframe)

                ShownPictures().use { third ->
                    viewer.setSurface(third.surface)
                    stream(host, picture, 30)
                    settle(host, picture)
                    assertTrue("nothing on the third surface: ${viewer.status()}", third.count > 0)
                    viewer.setSurface(null)
                }
            }
        }
        host.end(EndReason.TAKEN_OVER.wire)
        assertTrue(eventually { viewer.status().phase == ViewerPhase.ENDED })
        assertEquals(EndReason.TAKEN_OVER, viewer.status().endReason)
    }

    @Test
    fun aSurfaceGoneForTwoSecondsAsksForNoKeyframeUntilItIsBack() {
        val host = openPicture(loss = 0.0, id = 44)
        movingPicture().use { picture ->
            ShownPictures().use { first ->
                viewer.setSurface(first.surface)
                stream(host, picture, 30)
                settle(host, picture)
                assertTrue("nothing on the first surface", first.count > 0)
                viewer.setSurface(null)
            }
            // What was said before the surface went is heard first.
            host.listenFor(50)
            val gone = host.reports.size
            stream(host, picture, 2 * MovingPicture.FPS)
            val whileGone = host.reports.drop(gone)
            assertTrue("the viewer fell silent: ${whileGone.size} reports", whileGone.size >= MovingPicture.FPS)
            assertEquals("keyframes asked for with no surface", 0, whileGone.count { it.needsKeyframe })

            ShownPictures().use { second ->
                val back = host.reports.size
                val newestWhileGone = host.newestFrame
                val keyframesBefore = keyframesAsked
                viewer.setSurface(second.surface)
                assertTrue(
                    "no keyframe asked for",
                    eventually { host.listenFor(5).let { host.reports.drop(back).any { it.needsKeyframe } } },
                )
                stream(host, picture, 60)
                settle(host, picture)
                Log.i("ScreenViewerTest", "asked for ${keyframesAsked - keyframesBefore} keyframes once the surface was back")
                assertTrue("nothing on the second surface: ${viewer.status()}", second.count > 0)
                assertFalse("still asking: ${viewer.status()}", host.reports.last().needsKeyframe)
                // A slow machine may ask more than once before its decoder has taken the first.
                val sinceAPictureLeft = host.reports.drop(back).dropWhile { it.ackFrame <= newestWhileGone }
                assertTrue("nothing was shown after the return: ${viewer.status()}", sinceAPictureLeft.isNotEmpty())
                assertTrue("asked again after a picture was shown", sinceAPictureLeft.none { it.needsKeyframe })
                viewer.setSurface(null)
            }
        }
    }

    @Test
    fun aFrameLostWithItsRepairStopsThePictureOnlyUntilTheNextKeyframe() {
        val host = openPicture(loss = 0.0, id = 45)
        ShownPictures().use { shown ->
            movingPicture().use { picture ->
                viewer.setSurface(shown.surface)
                stream(host, picture, 30)
                settle(host, picture)
                val lost = host.newestFrame + 1
                host.loseTheNextFrame()
                stream(host, picture, 60)
                settle(host, picture)
                val status = viewer.status()
                assertTrue("the gap was never reported", host.reports.any { it.hasGap && it.gapFrame == lost })
                assertTrue("the PC never started again", chainsBroken > 0)
                assertFalse("the gap is still reported", host.reports.last().hasGap)
                assertTrue("nothing was shown after the gap: $status", host.reports.last().ackFrame > lost)
                assertTrue("the lost frame is not counted: $status", status.numbers.framesLost > 0)
            }
        }
    }

    @Test
    fun soundPlaysOnlyWhileItIsOnAndStopsWithTheViewer() {
        val before = soundPlayers()
        val cipher = MediaCipher.CHACHA20_POLY1305
        val host = hostFor(43, cipher, loss = 0.0)
        val stream = offered(host, 43, cipher).copy(hasSound = true)
        assertTrue(viewer.open(ViewerOffer("127.0.0.1", pairingKey, stream, "")))
        assertTrue(host.waitForViewer())
        viewer.setSound(true)
        assertTrue("no player started", playSilenceUntil(host) { soundPlayers() > before })
        viewer.setSound(false)
        assertTrue("the player outlived the sound", playSilenceUntil(host) { soundPlayers() == before })
        viewer.setSound(true)
        assertTrue("no player started again", playSilenceUntil(host) { soundPlayers() > before })
        viewer.close()
        assertTrue("the player outlived the viewer", eventually { soundPlayers() == before })
    }

    private fun assertThePictureWasShown(
        host: FakeScreenHost,
        status: ViewerStatus,
        shown: ShownPictures,
        told: String,
    ) {
        // One passed over for a newer one is as it should be; how many depends on how busy the machine is.
        assertTrue("few frames were shown: $told", status.numbers.framesShown >= host.newestFrame / 2)
        assertTrue("the surface saw too few pictures: $told", shown.count >= host.newestFrame / 2)
        // The Android 9 emulator's encoder makes black of whatever it is given, so nothing can move there.
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
            assertTrue("the picture on the surface did not move: ${shown.bars()}", shown.bars().distinct().size > FRAMES / 4)
        }
    }

    private fun assertNothingIsReordered(picture: MovingPicture) {
        val limits = checkNotNull(picture.limits) { "the stream says nothing of reordering" }
        Log.i("ScreenViewerTest", "$limits")
        assertEquals("the stream says something is reordered", 0, limits.reordered)
        assertTrue("it holds more than it refers to: $limits", limits.held <= limits.references)
    }

    private fun openPicture(
        loss: Double,
        id: Long,
        video: StreamVideo = StreamVideo(VideoCodec.H264, MovingPicture.WIDTH, MovingPicture.HEIGHT, MovingPicture.FPS),
    ): FakeScreenHost {
        // The faster cipher where the CPU has it, as the PC would choose.
        val cipher = if (viewers.hasHardwareAes) MediaCipher.AES_256_GCM else MediaCipher.CHACHA20_POLY1305
        val host = hostFor(id, cipher, loss)
        val stream = offered(host, id, cipher).copy(video = video, maxFrameBytes = 1_000_000)
        assertTrue(viewer.open(ViewerOffer("127.0.0.1", pairingKey, stream, h264Decoder(video))))
        assertTrue("the viewer never spoke", host.waitForViewer())
        return host
    }

    // A stream of sound alone, until it is given a picture.
    private fun offered(
        host: FakeScreenHost,
        id: Long,
        cipher: MediaCipher,
    ) = ScreenStream(id, host.port, bytesToHex(salt), viewer.tag, cipher, null, hasSound = false, reportEveryFrames = 1, maxFrameBytes = 0)

    private fun hostFor(
        id: Long,
        cipher: MediaCipher,
        loss: Double,
    ): FakeScreenHost {
        val aes = cipher == MediaCipher.AES_256_GCM
        val salts = StreamSalts(salt, hexToBytes(checkNotNull(viewer.saltForThePc()).hex))
        return FakeScreenHost(pairingKey, salts, id.toInt(), aes, viewer.port, loss).also { host = it }
    }

    private fun h264Decoder(video: StreamVideo): String {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, video.width, video.height)
        return checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format))
    }

    private fun stream(
        host: FakeScreenHost,
        picture: MovingPicture,
        frames: Int,
    ) {
        repeat(frames) {
            sendWhenDue(host, picture)
            lastChange = host.newestFrame
        }
    }

    // As often as the stream's rate and the viewer's decoder allow.
    private fun sendWhenDue(
        host: FakeScreenHost,
        picture: MovingPicture,
        changes: Boolean = true,
    ) {
        val pace = host.pace ?: HostPace(US_PER_SECOND / MovingPicture.FPS).also { host.pace = it }
        waitUntilDue(host, pace)
        sendNext(host, picture, changes)
    }

    private fun waitUntilDue(
        host: FakeScreenHost,
        pace: HostPace,
    ) {
        host.drainIncoming()
        val until = SystemClock.uptimeMillis() + LONGEST_HOLD_MS
        var lastIdleUs = host.nowUs()
        while (!pace.mayOrder(host.nowUs())) {
            val now = host.nowUs()
            if ((pace.isPathHeld || pace.isBehind) && now - lastIdleUs >= IDLE_INTERVAL_US) {
                host.idle()
                lastIdleUs = now
            }
            host.listenFor(1)
            assertTrue("the PC was held for good: ${viewer.status()}", SystemClock.uptimeMillis() < until)
        }
    }

    // As the PC does: a keyframe when the viewer asks for one, or when a repair did not close a gap.
    private fun sendNext(
        host: FakeScreenHost,
        picture: MovingPicture,
        changes: Boolean,
    ) {
        if (needsKeyframe(host) && SystemClock.uptimeMillis() - keyframeAskedAt >= KEYFRAME_APART_MS) {
            keyframeAskedAt = SystemClock.uptimeMillis()
            if (host.isKeyframeAsked) {
                keyframesAsked++
            } else {
                chainsBroken++
                if (!host.isTheRepairLost) chainsBrokenForNothing++
            }
            picture.startAgain()
        }
        picture.next(changes).forEach { host.frame(it.bytes, it.isKeyframe) }
    }

    private fun needsKeyframe(host: FakeScreenHost) = host.isKeyframeAsked || host.isChainBroken

    // The PC's screen stands still. It sends the same picture until the viewer has shown the last
    // change, and then says only that it is there.
    private fun settle(
        host: FakeScreenHost,
        picture: MovingPicture,
    ) {
        var repeated = 0
        while (repeatsAStillPicture(lastChange, host.reports.last().ackFrame, repeated)) {
            sendWhenDue(host, picture, changes = false)
            repeated++
            stills++
        }
        eventually {
            standStill(host)
            if (needsKeyframe(host)) sendWhenDue(host, picture, changes = false)
            host.reports.last().ackFrame >= lastChange
        }
    }

    private fun standStill(host: FakeScreenHost) {
        host.idle()
        host.listenFor(100)
    }

    private fun playSilenceUntil(
        host: FakeScreenHost,
        holds: () -> Boolean,
    ): Boolean {
        repeat(1000) {
            if (holds()) return true
            host.sound(++soundSeq, OPUS_SILENCE)
            host.listenFor(5)
        }
        return false
    }

    private var soundSeq = 0
    private var keyframesAsked = 0
    private var keyframeAskedAt = 0L
    private var chainsBroken = 0
    private var chainsBrokenForNothing = 0
    private var lastChange = 0
    private var stills = 0

    // Android 9 lists every AAudio player as media, whatever its stream was opened for.
    private fun soundPlayers(): Int {
        val audio = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Android 8 was the first to list the players; before it there is one of ours or none.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return if (audio.isMusicActive) 1 else 0
        return audio.activePlaybackConfigurations.count { it.audioAttributes.usage in SOUND_USAGES }
    }

    // Android 15 refuses a process its network until it has noticed that the app is in use, which the
    // first test of a fresh process can outrun.
    private fun isTheNetworkOpen(): Boolean =
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
            try {
                socket.send(DatagramPacket(ByteArray(1), 1, socket.localSocketAddress))
                true
            } catch (_: IOException) {
                false
            }
        }

    private fun eventually(holds: () -> Boolean): Boolean {
        val until = SystemClock.uptimeMillis() + LONGEST_HOLD_MS
        while (SystemClock.uptimeMillis() < until) {
            if (holds()) return true
            SystemClock.sleep(10)
        }
        return false
    }

    private companion object {
        const val FRAMES = 240
        const val LONGEST_HOLD_MS = 20_000
        const val KEYFRAME_APART_MS = 250
        const val US_PER_SECOND = 1_000_000.0
        const val LARGE_WIDTH = 1920
        const val LARGE_HEIGHT = 1080
        const val LARGE_FRAMES = 400
        const val RECORDED_FRAMES = 10
        const val FASTEST_INTERVAL_US = 2_000.0
        const val IDLE_INTERVAL_US = 100_000L
        const val SLOW_PATH_BPS = 3_000_000L
        const val SLOW_PATH_FRAME_BYTES = 12_500
        const val SLOW_PATH_DURATION_US = 10_000_000L
        const val RECOVERY_LIMIT_US = 1_000_000L
        const val ON_TIME_US = 25_000L
        const val FILLER_OVERHEAD_BYTES = 6

        // Three the decoder holds by its nature, four that wait before the PC hears of it, the one being
        // decoded, and two on their way.
        const val MOST_DECODES_OLD = 10
        const val USUAL_DECODES_OLD = 5
        val SOUND_USAGES = setOf(AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_MEDIA)
        val OPUS_SILENCE = byteArrayOf(0xE4.toByte(), 0xFF.toByte(), 0xFE.toByte())
    }
}

/** A surface that remembers where the bar stood in every picture shown on it. */
private class ShownPictures(
    width: Int = MovingPicture.WIDTH,
    private val height: Int = MovingPicture.HEIGHT,
) : AutoCloseable {
    private val thread = HandlerThread("shown-pictures").apply { start() }
    private val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 4)
    private val seen = ConcurrentLinkedQueue<Int>()
    private val images = AtomicInteger()

    val surface get() = reader.surface
    val count get() = images.get()

    init {
        reader.setOnImageAvailableListener(::look, Handler(thread.looper))
    }

    fun bars(): List<Int> = seen.toList()

    private fun look(from: ImageReader) {
        from.acquireLatestImage()?.use { image ->
            images.incrementAndGet()
            seen += barIn(image)
        }
    }

    // Where the middle row turns bright.
    private fun barIn(image: Image): Int {
        val luma = image.planes[0]
        val row = height / 2 * luma.rowStride
        return (0 until MovingPicture.WIDTH).firstOrNull { luma.buffer.get(row + it * luma.pixelStride).toInt() and 0xFF > MIDDLE_GREY }
            ?: -1
    }

    override fun close() {
        thread.quitSafely()
        thread.join()
        reader.close()
    }

    private companion object {
        const val MIDDLE_GREY = 125
    }
}
