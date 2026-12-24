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
import com.tinkernorth.dish.core.model.deviceShowsAScreen
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.source.screen.NativeScreenViewers
import com.tinkernorth.dish.source.screen.ScreenViewer
import com.tinkernorth.dish.source.screen.ViewerOffer
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.screen.namesASoftwareCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
 * The whole native viewer on a device: a picture the platform encodes, sent over loopback through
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
        assumeTrue("the screen needs Android 9", deviceShowsAScreen(Build.VERSION.SDK_INT))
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
            MovingPicture().use { picture ->
                viewer.setSurface(shown.surface)
                stream(host, picture, FRAMES)
                settle(host, picture)
                assertNothingIsReordered(picture)
            }
            val status = viewer.status()
            val path = "${host.newestFrame} frames, ${host.datagramsLost} datagrams lost, ${host.reports.size} reports"
            val told = "$status, $path, $chainsBroken new starts, ${shown.count} images"
            Log.i("ScreenViewerTest", told)
            assertTrue("the path lost nothing: $told", host.datagramsLost > 0)
            assertEquals(told, ViewerPhase.STREAMING, status.phase)
            val held = host.newestFrame - host.reports.last().ackFrame
            Log.i("ScreenViewerTest", "$held frames never left the decoder")
            assertTrue("$held frames never left the decoder: $told", held <= heldBack(status.decoderName))
            // A decoder far slower than the stream has no room for a frame, and the PC starts again.
            if (chainsBroken == 0) assertTheWholePictureWasShown(host, status, shown, told)
            assertTrue("parity or repair filled no gap: $told", status.numbers.framesRepaired > 0)
            assertNotNull(told, status.numbers.roundTripUs)
            assertNotNull(told, status.numbers.latencyUs)
            assertNotNull(told, status.decoderName)
            val last = host.reports.last()
            assertTrue("the reports hide the loss: $told", last.receivedPackets < last.highestPacket + 1)
        }
    }

    @Test
    fun aSurfaceThatGoesAndAnotherThatComesLoseOnlyThePictureBetween() {
        val host = openPicture(loss = 0.0, id = 42)
        MovingPicture().use { picture ->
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
        MovingPicture().use { picture ->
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
                assertTrue("more keyframes than one return needs", keyframesAsked - keyframesBefore in 1..2)
                viewer.setSurface(null)
            }
        }
    }

    @Test
    fun aFrameLostWithItsRepairStopsThePictureOnlyUntilTheNextKeyframe() {
        val host = openPicture(loss = 0.0, id = 45)
        ShownPictures().use { shown ->
            MovingPicture().use { picture ->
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
        val stream = ScreenStream(43, host.port, bytesToHex(salt), cipher, null, hasSound = true, reportEveryFrames = 1, maxFrameBytes = 0)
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

    private fun assertTheWholePictureWasShown(
        host: FakeScreenHost,
        status: ViewerStatus,
        shown: ShownPictures,
        told: String,
    ) {
        assertEquals("a frame was given up: $told", 0L, status.numbers.framesLost)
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
    ): FakeScreenHost {
        // The faster cipher where the CPU has it, as the PC would choose.
        val cipher = if (viewers.hasHardwareAes) MediaCipher.AES_256_GCM else MediaCipher.CHACHA20_POLY1305
        val host = hostFor(id, cipher, loss)
        val video = StreamVideo(VideoCodec.H264, MovingPicture.WIDTH, MovingPicture.HEIGHT, MovingPicture.FPS)
        val stream =
            ScreenStream(id, host.port, bytesToHex(salt), cipher, video, hasSound = false, reportEveryFrames = 1, maxFrameBytes = 1_000_000)
        assertTrue(viewer.open(ViewerOffer("127.0.0.1", pairingKey, stream, h264Decoder())))
        assertTrue("the viewer never spoke", host.waitForViewer())
        return host
    }

    // Android 9's software decoder keeps its last pictures until more come, whatever it is asked. The
    // app never picks a software decoder; an emulator may have no other.
    private fun heldBack(decoder: String?): Int = if (namesASoftwareCodec(decoder.orEmpty())) SOFTWARE_HOLDS else 0

    private fun hostFor(
        id: Long,
        cipher: MediaCipher,
        loss: Double,
    ): FakeScreenHost {
        val aes = cipher == MediaCipher.AES_256_GCM
        return FakeScreenHost(pairingKey, salt, id.toInt(), aes, viewer.port, loss).also { host = it }
    }

    private fun h264Decoder(): String {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, MovingPicture.WIDTH, MovingPicture.HEIGHT)
        return checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format))
    }

    private fun stream(
        host: FakeScreenHost,
        picture: MovingPicture,
        frames: Int,
    ) {
        repeat(frames) {
            val due = SystemClock.uptimeMillis() + 1000 / MovingPicture.FPS
            sendNext(host, picture)
            host.listenFor(maxOf(due - SystemClock.uptimeMillis(), 1))
        }
    }

    // As the PC does: a keyframe when the viewer asks for one, or when a repair did not close a gap.
    private fun sendNext(
        host: FakeScreenHost,
        picture: MovingPicture,
    ) {
        if (needsKeyframe(host) && SystemClock.uptimeMillis() - keyframeAskedAt >= KEYFRAME_APART_MS) {
            keyframeAskedAt = SystemClock.uptimeMillis()
            if (host.reports.last().needsKeyframe) keyframesAsked++ else chainsBroken++
            picture.startAgain()
        }
        picture.next().forEach { host.frame(it.bytes, it.isKeyframe) }
    }

    private fun needsKeyframe(host: FakeScreenHost) = host.reports.lastOrNull()?.needsKeyframe == true || host.isChainBroken

    // The PC's screen stands still: it says so until the viewer has caught up, or has shown nothing
    // new for two seconds. A slow machine's software decoder may need longer than that in all.
    private fun settle(
        host: FakeScreenHost,
        picture: MovingPicture,
    ) {
        repeat(3) { standStill(host) }
        var idleRounds = 0
        while (host.reports.last().ackFrame != host.newestFrame && idleRounds < 20) {
            val before = host.reports.last().ackFrame
            if (needsKeyframe(host)) sendNext(host, picture)
            standStill(host)
            idleRounds = if (host.reports.last().ackFrame == before) idleRounds + 1 else 0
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

    // Android 9 lists every AAudio player as media, whatever its stream was opened for.
    private fun soundPlayers(): Int {
        val audio = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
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
        val until = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < until) {
            if (holds()) return true
            SystemClock.sleep(10)
        }
        return false
    }

    private companion object {
        const val FRAMES = 240
        const val KEYFRAME_APART_MS = 250
        const val SOFTWARE_HOLDS = 4
        val SOUND_USAGES = setOf(AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_MEDIA)
        val OPUS_SILENCE = byteArrayOf(0xE4.toByte(), 0xFF.toByte(), 0xFE.toByte())
    }
}

/** A surface that remembers where the bar stood in every picture shown on it. */
private class ShownPictures : AutoCloseable {
    private val thread = HandlerThread("shown-pictures").apply { start() }
    private val reader = ImageReader.newInstance(MovingPicture.WIDTH, MovingPicture.HEIGHT, ImageFormat.YUV_420_888, 4)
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
        val row = MovingPicture.HEIGHT / 2 * luma.rowStride
        return (0 until MovingPicture.WIDTH).firstOrNull { luma.buffer.get(row + it * luma.pixelStride).toInt() and 0xFF > MIDDLE_GREY }
            ?: -1
    }

    override fun close() {
        reader.close()
        thread.quitSafely()
    }

    private companion object {
        const val MIDDLE_GREY = 125
    }
}
