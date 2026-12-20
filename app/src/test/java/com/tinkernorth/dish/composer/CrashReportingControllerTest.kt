// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.tinkernorth.dish.architecture.testing.probe
import com.tinkernorth.dish.source.store.CrashReportingStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashReportingControllerTest {
    private lateinit var context: Context
    private lateinit var store: CrashReportingStore
    private lateinit var scope: TestScope

    private val enabledFlow = MutableStateFlow(false)

    @Before
    fun setUp() {
        mockkStatic(Log::class, FirebaseApp::class, FirebaseCrashlytics::class)
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        // Drives apply down the "Firebase not initialised" branch by default.
        every { FirebaseApp.getApps(any()) } returns emptyList()
        every { FirebaseApp.initializeApp(any()) } returns null

        context = mockk(relaxed = true)
        enabledFlow.value = false
        store = mockk(relaxed = true) { every { state } returns enabledFlow }
        scope = TestScope(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class, FirebaseApp::class, FirebaseCrashlytics::class)
    }

    private fun controller() = CrashReportingController(context, store, scope)

    @Test
    fun `opted-out launch skips Firebase initialization while opt-in triggers lazy init`() {
        val probe = controller().probe()
        probe.start()
        scope.testScheduler.runCurrent()
        verify(exactly = 0) { FirebaseApp.initializeApp(context) }
        verify(exactly = 0) { FirebaseCrashlytics.getInstance() }

        enabledFlow.value = true
        scope.testScheduler.runCurrent()
        verify(exactly = 1) { FirebaseApp.initializeApp(context) }
        verify(exactly = 0) { FirebaseCrashlytics.getInstance() }
    }

    @Test
    fun `opt-in lazily initializes Firebase and enables Crashlytics when google-services is present`() {
        val app = mockk<FirebaseApp>()
        val crashlytics = mockk<FirebaseCrashlytics>(relaxed = true)
        var initialized = false
        every { FirebaseApp.getApps(context) } answers { if (initialized) listOf(app) else emptyList() }
        every { FirebaseApp.initializeApp(context) } answers {
            initialized = true
            app
        }
        every { FirebaseCrashlytics.getInstance() } returns crashlytics

        enabledFlow.value = true
        controller().probe().start()
        scope.testScheduler.runCurrent()

        verify(exactly = 1) { FirebaseApp.initializeApp(context) }
        verify(exactly = 1) { crashlytics.isCrashlyticsCollectionEnabled = true }
    }

    @Test
    fun `onStop does not cancel the collection so a later emission still applies`() {
        val probe = controller().probe()
        probe.start()
        scope.testScheduler.runCurrent()
        verify(exactly = 0) { FirebaseApp.initializeApp(context) }

        probe.stop()
        scope.testScheduler.runCurrent()

        // Process-scoped controller keeps collecting after ON_STOP, so the flip must still reach apply.
        enabledFlow.value = true
        scope.testScheduler.runCurrent()
        verify(exactly = 1) { FirebaseApp.initializeApp(context) }
    }

    @Test
    fun `a FirebaseApp initializeApp failure is swallowed and the collector survives`() {
        every { FirebaseApp.initializeApp(context) } throws IllegalStateException("bad config")
        enabledFlow.value = true
        controller().probe().start()
        scope.testScheduler.runCurrent()
        verify(exactly = 1) { FirebaseApp.initializeApp(context) }

        enabledFlow.value = false
        scope.testScheduler.runCurrent()
        enabledFlow.value = true
        scope.testScheduler.runCurrent()
        verify(exactly = 2) { FirebaseApp.initializeApp(context) }
    }

    @Test
    fun `a non-fatal is dropped when Firebase is not initialised`() {
        controller().recordNonFatal(IllegalStateException("refused"))
        verify(exactly = 0) { FirebaseCrashlytics.getInstance() }
    }

    @Test
    fun `a non-fatal reaches Crashlytics when Firebase is initialised`() {
        every { FirebaseApp.getApps(any()) } returns listOf(mockk())
        val crashlytics = mockk<FirebaseCrashlytics>(relaxed = true)
        every { FirebaseCrashlytics.getInstance() } returns crashlytics
        val error = IllegalStateException("refused")
        controller().recordNonFatal(error)
        verify(exactly = 1) { crashlytics.recordException(error) }
    }

    @Test
    fun `a Crashlytics failure while recording is swallowed`() {
        every { FirebaseApp.getApps(any()) } returns listOf(mockk())
        every { FirebaseCrashlytics.getInstance() } throws IllegalStateException("not ready")
        controller().recordNonFatal(IllegalStateException("refused"))
        verify(exactly = 1) { FirebaseCrashlytics.getInstance() }
    }

    @Test
    fun `apply forwards an opt-in to Crashlytics when Firebase is up`() {
        every { FirebaseApp.getApps(any()) } returns listOf(mockk())
        val crashlytics = mockk<FirebaseCrashlytics>(relaxed = true)
        every { FirebaseCrashlytics.getInstance() } returns crashlytics
        enabledFlow.value = true

        controller().probe().start()
        scope.testScheduler.runCurrent()

        verify(exactly = 1) { crashlytics.isCrashlyticsCollectionEnabled = true }
    }

    @Test
    fun `apply forwards an opt-out to Crashlytics when Firebase is up`() {
        every { FirebaseApp.getApps(any()) } returns listOf(mockk())
        val crashlytics = mockk<FirebaseCrashlytics>(relaxed = true)
        every { FirebaseCrashlytics.getInstance() } returns crashlytics
        enabledFlow.value = true
        controller().probe().start()
        scope.testScheduler.runCurrent()

        enabledFlow.value = false
        scope.testScheduler.runCurrent()

        verify(exactly = 1) { crashlytics.isCrashlyticsCollectionEnabled = false }
    }

    @Test
    fun `a Crashlytics failure in apply is swallowed and the collector survives`() {
        every { FirebaseApp.getApps(any()) } returns listOf(mockk())
        every { FirebaseCrashlytics.getInstance() } throws IllegalStateException("not ready")
        controller().probe().start()
        scope.testScheduler.runCurrent()
        verify(exactly = 1) { FirebaseCrashlytics.getInstance() }

        enabledFlow.value = true
        scope.testScheduler.runCurrent()

        verify(exactly = 2) { FirebaseCrashlytics.getInstance() }
    }
}
