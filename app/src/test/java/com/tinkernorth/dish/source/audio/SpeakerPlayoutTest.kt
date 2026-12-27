// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.audio

import android.media.AudioTrack
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SpeakerPlayoutTest {
    private class CapturingExecutor : Executor {
        val tasks = ConcurrentLinkedQueue<Runnable>()

        override fun execute(command: Runnable) {
            tasks += command
        }

        fun drainAll() {
            while (true) {
                val task = tasks.poll() ?: return
                task.run()
            }
        }
    }

    @Test
    fun `mid-write close offloads AudioTrack stop and release onto teardownExecutor instead of AudioDispatch`() {
        val enteredWrite = CountDownLatch(1)
        val allowWriteReturn = CountDownLatch(1)
        val releaseThread = AtomicReference<Thread?>()
        val track =
            mockk<AudioTrack>(relaxed = true) {
                every { underrunCount } returns 0
                every { write(any<ShortArray>(), any(), any(), any()) } answers {
                    enteredWrite.countDown()
                    check(allowWriteReturn.await(5, TimeUnit.SECONDS))
                    firstArg<ShortArray>().size
                }
                every { release() } answers { releaseThread.set(Thread.currentThread()) }
            }
        val executor = CapturingExecutor()
        val session =
            AudioTrackSpeakerSink.TrackSession(
                track = track,
                startThresholdSamples = SpeakerEngine.FRAME_SAMPLES * 2,
                channels = PlayoutLane.STEREO_CHANNELS,
                pairOffset = 0,
                teardownExecutor = executor,
            )

        val pcm = ShortArray(SpeakerEngine.FRAME_SAMPLES)
        val writerThread =
            Thread(
                { session.write(pcm) },
                "TestAudioDispatch",
            )
        writerThread.start()
        assertTrue("writer should enter track.write", enteredWrite.await(5, TimeUnit.SECONDS))

        // Cold caller closes while write is active: must not touch track.stop/release while write runs.
        session.close()
        verify(exactly = 0) { track.stop() }
        verify(exactly = 0) { track.release() }
        assertTrue("teardown must not enqueue until writer exits", executor.tasks.isEmpty())

        // Writer exits: AudioDispatch must NOT invoke stop/release inline; it enqueues teardownExecutor.
        allowWriteReturn.countDown()
        writerThread.join(5_000)
        assertFalse(writerThread.isAlive)
        verify(exactly = 0) { track.stop() }
        verify(exactly = 0) { track.release() }
        assertEquals("exiting writer must schedule exactly one teardown task", 1, executor.tasks.size)

        executor.drainAll()
        verify(exactly = 1) { track.stop() }
        verify(exactly = 1) { track.release() }
        assertEquals(Thread.currentThread(), releaseThread.get())
    }

    @Test
    fun `idle close releases synchronously once and ignores subsequent writes or repeat closes`() {
        val track = mockk<AudioTrack>(relaxed = true)
        val executor = CapturingExecutor()
        val session =
            AudioTrackSpeakerSink.TrackSession(
                track = track,
                startThresholdSamples = SpeakerEngine.FRAME_SAMPLES * 2,
                channels = PlayoutLane.STEREO_CHANNELS,
                pairOffset = 0,
                teardownExecutor = executor,
            )

        session.close()
        session.close()
        assertEquals(0, session.write(ShortArray(SpeakerEngine.FRAME_SAMPLES)))
        assertTrue("idle close releases on caller thread directly", executor.tasks.isEmpty())
        verify(exactly = 1) { track.stop() }
        verify(exactly = 1) { track.release() }
    }
}
