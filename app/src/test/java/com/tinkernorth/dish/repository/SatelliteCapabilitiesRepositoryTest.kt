// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostDisplayStrategy
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.net.HttpReply
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntime
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SatelliteCapabilitiesRepositoryTest {
    private val gateway = mockk<DiscoveryGateway>()
    private val hostFeaturesStore = SatelliteHostFeaturesStore()
    private val runtimeStore = SatelliteHostRuntimeStore()
    private val repo =
        SatelliteCapabilitiesRepository(gateway, Json { ignoreUnknownKeys = true }, hostFeaturesStore, runtimeStore)
    private val server = DiscoveredServer(name = "Pc", ip = "10.0.0.5", udpPort = 9876, machineId = "m1")

    private fun body(
        motionAvailable: Boolean,
        rumbleSupported: Boolean,
        backendAvailable: Boolean = true,
    ): String =
        """{"protocolVersion":1,"serverVersion":"1.6.0","maxControllers":16,""" +
            """"backend":{"id":"vigem","supported":true,"available":$backendAvailable,"errorCode":null},""" +
            """"motion":{"available":$motionAvailable},""" +
            """"host":{"catalog":{"supported":true},""" +
            """"mouseControl":{"supported":true,"available":true},""" +
            """"keyboardControl":{"supported":false},""" +
            """"rumble":{"supported":$rumbleSupported,"available":$rumbleSupported}}}"""

    private fun unavailableReply() = HttpReply(200, body(motionAvailable = true, rumbleSupported = true, backendAvailable = false), null)

    @Test
    fun `a late probe cannot seed a driver warning after disconnect even when the store was empty`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } coAnswers {
                hostFeaturesStore.clearRuntimeBackendState("sat-1")
                unavailableReply()
            }

            repo.refresh(server, "sat-1")
            assertFalse(hostFeaturesStore.featuresFor("sat-1")?.backendUnavailable == true)
        }

    @Test
    fun `a successful apply outranks an older probe even when the driver already looked healthy`() =
        runTest {
            hostFeaturesStore.setFeatures("sat-1", HostFeatureSet.SATELLITE_DEFAULT)
            coEvery { gateway.serverCapabilities(any(), any()) } coAnswers {
                hostFeaturesStore.noteApplyBackendAvailability("sat-1", backendUnavailable = false)
                unavailableReply()
            }

            repo.refresh(server, "sat-1")
            assertEquals(false, hostFeaturesStore.featuresFor("sat-1")?.backendUnavailable)
            coEvery { gateway.serverCapabilities(any(), any()) } returns unavailableReply()
            repo.refresh(server, "sat-1")
            assertEquals(true, hostFeaturesStore.featuresFor("sat-1")?.backendUnavailable)
        }

    @Test
    fun `a controller refusal supersedes only the driver verdict and preserves the probes audio`() =
        runTest {
            val audio = bodyWithControllerAudio(enabled = true, mic = true, speaker = true)
            coEvery { gateway.serverCapabilities(any(), any()) } coAnswers {
                hostFeaturesStore.noteApplyBackendAvailability("sat-1", backendUnavailable = true)
                HttpReply(200, audio, null)
            }

            repo.refresh(server, "sat-1")
            val host = hostFeaturesStore.featuresFor("sat-1")
            assertEquals(true, host?.backendUnavailable)
            assertEquals(true, host?.controllerMic)
            assertEquals(true, host?.controllerSpeaker)
        }

    @Test
    fun `a late probe cannot recreate the driver warning at a former address`() =
        runTest {
            hostFeaturesStore.setFeatures("sat-1", HostFeatureSet.SATELLITE_DEFAULT)
            coEvery { gateway.serverCapabilities(any(), any()) } coAnswers {
                hostFeaturesStore.migrateConnection("sat-1", "sat-2")
                unavailableReply()
            }

            repo.refresh(server, "sat-1")
            assertNull(hostFeaturesStore.featuresFor("sat-1"))
            assertFalse(hostFeaturesStore.featuresFor("sat-2")?.backendUnavailable == true)
        }

    @Test
    fun `the last probe started for this PC wins when the replies arrive in reverse order`() =
        runTest {
            val current = server.copy(ip = "10.0.0.6")
            coEvery { gateway.serverCapabilities(current.ip, any()) } returns
                HttpReply(200, body(motionAvailable = true, rumbleSupported = true), null)
            coEvery { gateway.serverCapabilities(server.ip, any()) } coAnswers {
                repo.refresh(current, "sat-1")
                unavailableReply()
            }

            repo.refresh(server, "sat-1")
            assertEquals(false, hostFeaturesStore.featuresFor("sat-1")?.backendUnavailable)
            assertEquals(true, repo.lastFetched("sat-1")?.backend?.available)
        }

    @Test
    fun `a host block seeds the host layer and the runtime store`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, body(motionAvailable = false, rumbleSupported = false), null)

            val caps = repo.refresh(server, "sat-1")

            assertEquals("1.6.0", caps?.serverVersion)
            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.mouseControl == true)
            assertFalse(host?.keyboardControl == true)
            assertFalse(host?.rumbleReturn == true) // host explicitly reports no rumble
            // Motion backend down → the pre-bind runtime store reflects it.
            assertFalse(runtimeStore.runtimeFor("sat-1")?.motionBackendOk == true)
        }

    @Test
    fun `a richer catalog read is not clobbered by the capabilities probe`() =
        runTest {
            // The catalog already populated the host layer; setIfAbsent must leave it intact.
            val fromCatalog =
                HostFeatureSet(
                    hasCatalog = true,
                    mouseControl = true,
                    keyboardControl = false,
                    rumbleReturn = true,
                )
            hostFeaturesStore.setFeatures("sat-1", fromCatalog)
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, body(motionAvailable = true, rumbleSupported = true), null)

            repo.refresh(server, "sat-1")

            assertEquals(fromCatalog, hostFeaturesStore.featuresFor("sat-1"))
            // Runtime is still published regardless.
            assertTrue(runtimeStore.runtimeFor("sat-1")?.motionBackendOk == true)
        }

    @Test
    fun `the host block seeds features even while the motion backend is down`() =
        runTest {
            // Decouples the static seed (present) from the runtime read (down right now):
            // the headline item-5 scenario.
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, body(motionAvailable = false, rumbleSupported = true), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.mouseControl == true)
            assertTrue(host?.rumbleReturn == true)
            assertFalse(runtimeStore.runtimeFor("sat-1")?.motionBackendOk == true)
        }

    @Test
    fun `the last capabilities fetched are kept for a support report`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, body(motionAvailable = true, rumbleSupported = true), null)
            assertNull(repo.lastFetched("sat-1"))

            repo.refresh(server, "sat-1")

            assertEquals("1.6.0", repo.lastFetched("sat-1")?.serverVersion)
        }

    @Test
    fun `a failed fetch keeps the capabilities fetched before it`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, body(motionAvailable = true, rumbleSupported = true), null)
            repo.refresh(server, "sat-1")
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(404, "", null)

            repo.refresh(server, "sat-1")

            assertEquals("1.6.0", repo.lastFetched("sat-1")?.serverVersion)
        }

    @Test
    fun `a non-200 reply yields null and writes nothing`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(404, "", null)

            assertNull(repo.refresh(server, "sat-1"))
            assertNull(hostFeaturesStore.featuresFor("sat-1"))
            assertNull(runtimeStore.runtimeFor("sat-1"))
        }

    @Test
    fun `an older satellite without a host block leaves the host layer untouched`() =
        runTest {
            val legacyBody =
                """{"protocolVersion":1,"serverVersion":"1.5.0","maxControllers":16,""" +
                    """"backend":{"id":"vigem","supported":true,"available":true,"errorCode":null},""" +
                    """"motion":{"available":true}}"""
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, legacyBody, null)

            repo.refresh(server, "sat-1")

            assertNull(hostFeaturesStore.featuresFor("sat-1")) // no host block → no optimistic clobber
            assertTrue(runtimeStore.runtimeFor("sat-1")?.motionBackendOk == true)
        }

    @Test
    fun `a transport failure yields null and writes nothing`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } throws RuntimeException("ECONNREFUSED")

            assertNull(repo.refresh(server, "sat-1"))
            assertNull(hostFeaturesStore.featuresFor("sat-1"))
            assertNull(runtimeStore.runtimeFor("sat-1"))
        }

    @Test
    fun `a malformed 200 body yields null and writes neither store`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, "not json", null)

            assertNull(repo.refresh(server, "sat-1"))
            assertNull(hostFeaturesStore.featuresFor("sat-1"))
            assertNull(runtimeStore.runtimeFor("sat-1"))
        }

    @Test
    fun `an empty 200 body yields null and writes nothing`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, "", null)

            assertNull(repo.refresh(server, "sat-1"))
            assertNull(hostFeaturesStore.featuresFor("sat-1"))
            assertNull(runtimeStore.runtimeFor("sat-1"))
        }

    // ── controller audio: only this document carries the host's `audio` verdict ──

    private fun bodyWithBackends(
        available: Boolean,
        audio: Boolean,
    ): String =
        """{"protocolVersion":2,"serverVersion":"1.7.0","maxControllers":16,""" +
            """"backend":{"id":"hidmaestro","supported":true,"available":true,"errorCode":null},""" +
            """"backends":[{"id":"vigem","kernelMode":true,"audio":false,"available":true,"errorCode":null},""" +
            """{"id":"hidmaestro","kernelMode":false,"audio":$audio,"available":$available,"errorCode":null}],""" +
            """"motion":{"available":true},""" +
            """"host":{"catalog":{"supported":true},""" +
            """"mouseControl":{"supported":true,"available":true},""" +
            """"keyboardControl":{"supported":false},""" +
            """"rumble":{"supported":true,"available":true}}}"""

    // The direction-split host block, which supersedes the per-backend flag where present.
    // Carries an audio-capable backend throughout, so every assertion below is the BLOCK
    // being obeyed rather than the fallback quietly agreeing with it.
    private fun bodyWithControllerAudio(
        enabled: Boolean,
        mic: Boolean,
        speaker: Boolean,
        hapticAudio: Boolean = false,
    ): String =
        """{"protocolVersion":2,"serverVersion":"1.8.0","maxControllers":16,""" +
            """"backend":{"id":"hidmaestro","supported":true,"available":true,"errorCode":null},""" +
            """"backends":[{"id":"hidmaestro","kernelMode":false,"audio":true,"available":true,"errorCode":null}],""" +
            """"motion":{"available":true},""" +
            """"host":{"catalog":{"supported":true},""" +
            """"mouseControl":{"supported":true,"available":true},""" +
            """"keyboardControl":{"supported":false},""" +
            """"rumble":{"supported":true,"available":true}},""" +
            """"controllerAudio":{"enabled":$enabled,"mic":$mic,"speaker":$speaker,"hapticAudio":$hapticAudio}}"""

    @Test
    fun `the controllerAudio block lands both directions`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = true, mic = true, speaker = true), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.controllerMic == true)
            assertTrue(host?.controllerSpeaker == true)
        }

    @Test
    fun `the haptics lane lands in the store and survives the catalog's write`() =
        runTest {
            // Catalog first, as the Live transition often orders it: setIfAbsent is a no-op and
            // only the audio merge can carry the lane; then a second catalog write must keep it.
            val fromCatalog =
                HostFeatureSet(
                    hasCatalog = true,
                    mouseControl = true,
                    keyboardControl = false,
                    rumbleReturn = true,
                )
            hostFeaturesStore.setFeatures("sat-1", fromCatalog)
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = true, mic = true, speaker = true, hapticAudio = true), null)

            repo.refresh(server, "sat-1")
            assertTrue(hostFeaturesStore.featuresFor("sat-1")?.controllerHapticAudio == true)

            hostFeaturesStore.setFeatures("sat-1", fromCatalog)
            assertTrue(hostFeaturesStore.featuresFor("sat-1")?.controllerHapticAudio == true)
        }

    @Test
    fun `a host that switched the microphone off keeps its speaker`() =
        runTest {
            // The two switches gate the WIRE, not the persona: the pad still has both
            // endpoints, so muting one direction must not take the other down with it.
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = true, mic = false, speaker = true), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertFalse(host?.controllerMic == true)
            assertTrue(host?.controllerSpeaker == true)
        }

    @Test
    fun `a host that switched the speaker off keeps its microphone`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = true, mic = true, speaker = false), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.controllerMic == true)
            assertFalse(host?.controllerSpeaker == true)
        }

    @Test
    fun `a disabled block forces both directions off, over an audio-capable backend`() =
        runTest {
            // The master switch is off while the direction switches and the backend all still
            // say yes: the block is the host's own verdict and outranks both.
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = false, mic = true, speaker = true), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertFalse(host?.controllerMic == true)
            assertFalse(host?.controllerSpeaker == true)
        }

    @Test
    fun `unknown keys in and around the block cannot break the parse`() =
        runTest {
            // The block is additive and so is whatever the host adds to it next. A field the
            // client has never heard of must not cost it the fields it does know, which is the
            // failure that would land as "audio silently stopped working after a host update".
            val futureBody =
                """{"protocolVersion":3,"serverVersion":"1.9.0","maxControllers":16,"quantumMode":true,""" +
                    """"backend":{"id":"hidmaestro","supported":true,"available":true,"errorCode":null},""" +
                    """"backends":[{"id":"hidmaestro","audio":true,"available":true,"telepathy":"maybe"}],""" +
                    """"motion":{"available":true},""" +
                    """"host":{"catalog":{"supported":true},""" +
                    """"mouseControl":{"supported":true,"available":true},""" +
                    """"keyboardControl":{"supported":false},""" +
                    """"rumble":{"supported":true,"available":true}},""" +
                    """"controllerAudio":{"enabled":true,"mic":true,"speaker":false,"headset":"future"}}"""
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, futureBody, null)

            val caps = repo.refresh(server, "sat-1")

            assertEquals("1.9.0", caps?.serverVersion)
            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.controllerMic == true)
            assertFalse(host?.controllerSpeaker == true)
        }

    @Test
    fun `an audio-capable backend switches controller audio on when the block is absent`() =
        runTest {
            // The satellite carries audio but predates the host block: the per-backend flag is
            // all there is, and it answers for both directions or the feature disappears on
            // every host older than the block.
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithBackends(available = true, audio = true), null)

            repo.refresh(server, "sat-1")

            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.controllerMic == true)
            assertTrue(host?.controllerSpeaker == true)
        }

    @Test
    fun `the audio verdict lands even when a catalog read already owns the entry`() =
        runTest {
            // setIfAbsent leaves the catalog's richer read alone, so audio has to merge in
            // on its own or the whole feature would be invisible after a cached catalog.
            val fromCatalog =
                HostFeatureSet(
                    hasCatalog = true,
                    mouseControl = true,
                    keyboardControl = false,
                    rumbleReturn = true,
                )
            hostFeaturesStore.setFeatures("sat-1", fromCatalog)
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithControllerAudio(enabled = true, mic = true, speaker = false), null)

            repo.refresh(server, "sat-1")

            assertEquals(
                fromCatalog.copy(controllerMic = true, controllerSpeaker = false),
                hostFeaturesStore.featuresFor("sat-1"),
            )
        }

    @Test
    fun `a host with controller audio switched off reports none`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithBackends(available = true, audio = false), null)

            repo.refresh(server, "sat-1")

            assertFalse(hostFeaturesStore.featuresFor("sat-1")?.controllerMic == true)
            assertFalse(hostFeaturesStore.featuresFor("sat-1")?.controllerSpeaker == true)
        }

    @Test
    fun `an audio backend that cannot open its bus offers nothing`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns
                HttpReply(200, bodyWithBackends(available = false, audio = true), null)

            repo.refresh(server, "sat-1")

            assertFalse(hostFeaturesStore.featuresFor("sat-1")?.controllerMic == true)
            assertFalse(hostFeaturesStore.featuresFor("sat-1")?.controllerSpeaker == true)
        }

    @Test
    fun `an older satellite with no backends array creates no entry from the audio merge`() =
        runTest {
            // The verdict is false either way, and writing it must not conjure a host
            // entry where the absent-host-block rule deliberately left none.
            val legacyBody =
                """{"protocolVersion":1,"serverVersion":"1.5.0","maxControllers":16,""" +
                    """"backend":{"id":"vigem","supported":true,"available":true,"errorCode":null},""" +
                    """"motion":{"available":true}}"""
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, legacyBody, null)

            repo.refresh(server, "sat-1")

            assertNull(hostFeaturesStore.featuresFor("sat-1"))
        }

    @Test
    fun `an absent motion block records the backend as up`() =
        runTest {
            // motion is nullable: a host block with no motion field means backend-up, not down.
            val noMotionBody =
                """{"protocolVersion":1,"serverVersion":"1.6.0","maxControllers":16,""" +
                    """"backend":{"id":"vigem","supported":true,"available":true,"errorCode":null},""" +
                    """"host":{"catalog":{"supported":true},""" +
                    """"mouseControl":{"supported":true,"available":true},""" +
                    """"keyboardControl":{"supported":false},""" +
                    """"rumble":{"supported":false,"available":false}}}"""
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, noMotionBody, null)

            repo.refresh(server, "sat-1")

            assertEquals(SatelliteHostRuntime(motionBackendOk = true), runtimeStore.runtimeFor("sat-1"))
        }

    private fun d95CapabilitiesBody(): String =
        """{"protocolVersion":6,"serverVersion":"2.7.0","maxControllers":16,""" +
            """"backend":{"id":"vigem","supported":true,"available":true,"errorCode":null},""" +
            """"motion":{"available":true},""" +
            """"host":{"catalog":{"supported":true},""" +
            """"mouseControl":{"supported":true,"available":true},""" +
            """"keyboardControl":{"supported":false},""" +
            """"rumble":{"supported":true,"available":true},""" +
            """"screen":{"supported":true,"available":true,"strategyConfigured":"auto",""" +
            """"strategyActive":"virtual_driver_encode",""" +
            """"strategies":[{"id":"auto","supported":true,"available":true,"reason":null},""" +
            """{"id":"virtual_driver_encode","supported":true,"available":true,"reason":null}],""" +
            """"virtualDisplayDriver":{"id":"satellite","installed":true,"version":"1.0.0.100",""" +
            """"bundledVersion":"1.0.0.100","versionState":"current","inDriverEncode":true,"maxRefreshHz":1000},""" +
            """"hdrMode":"auto","hdr10Supported":true,"matchClientMode":true,"refreshMultiplier":"2x",""" +
            """"blankPhysicalSupported":true,"blankPhysicalEnabled":false,""" +
            """"encoderName":"NVIDIA GeForce RTX 4090 (NVENC)","softwareEncoder":false,""" +
            """"displays":[{"id":"disp:1","label":"Display 1","width":2560,"height":1440,""" +
            """"refreshHz":144,"hdr10":true,"primary":true,"virtual":false}]},""" +
            """"sound":{"supported":true,"available":true,"strategyConfigured":"auto",""" +
            """"strategyActive":"virtual_sink","periodMs":5.0}}}"""

    @Test
    fun `additive D-95 host screen and sound capabilities populate screenPipeline and survive catalog merge`() =
        runTest {
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, d95CapabilitiesBody(), null)

            val caps = repo.refresh(server, "sat-1")
            val screenCaps = caps?.host?.screen
            assertEquals("satellite", screenCaps?.virtualDisplayDriver?.id)
            assertEquals(1000, screenCaps?.virtualDisplayDriver?.maxRefreshHz)
            assertEquals(1, screenCaps?.displays?.size)
            val expectedPipeline =
                HostScreenPipeline(
                    displayStrategyConfigured = "auto",
                    displayStrategyActive = HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
                    hdrMode = "auto",
                    hdr10Supported = true,
                    encoderName = "NVIDIA GeForce RTX 4090 (NVENC)",
                    softwareEncoder = false,
                    soundStrategyConfigured = "auto",
                    soundStrategyActive = HostSoundStrategy.VIRTUAL_SINK,
                    soundPeriodMs = 5.0,
                )
            assertEquals(expectedPipeline, hostFeaturesStore.featuresFor("sat-1")?.screenPipeline)

            val fromCatalog =
                HostFeatureSet(
                    hasCatalog = true,
                    mouseControl = true,
                    keyboardControl = false,
                    rumbleReturn = true,
                    screen = true,
                    sound = true,
                    protocolVersion = 6,
                )
            hostFeaturesStore.setFeatures("sat-1", fromCatalog)
            assertEquals(expectedPipeline, hostFeaturesStore.featuresFor("sat-1")?.screenPipeline)
        }

    @Test
    fun `pre-D-95 host screen and sound capabilities keep screenPipeline null`() =
        runTest {
            val preD95Body =
                """{"protocolVersion":6,"serverVersion":"2.6.0","maxControllers":16,""" +
                    """"backend":{"id":"vigem","supported":true,"available":true,"errorCode":null},""" +
                    """"host":{"catalog":{"supported":true},""" +
                    """"mouseControl":{"supported":true,"available":true},""" +
                    """"keyboardControl":{"supported":false},""" +
                    """"rumble":{"supported":true,"available":true},""" +
                    """"screen":{"supported":true,"available":true},""" +
                    """"sound":{"supported":true,"available":true}}}"""
            coEvery { gateway.serverCapabilities(any(), any()) } returns HttpReply(200, preD95Body, null)

            repo.refresh(server, "sat-1")
            val host = hostFeaturesStore.featuresFor("sat-1")
            assertTrue(host?.screen == true)
            assertTrue(host?.sound == true)
            assertNull(host?.screenPipeline)
        }
}
