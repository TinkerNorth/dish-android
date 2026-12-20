// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.tinkernorth.dish.architecture.abstracts.AbstractController
import com.tinkernorth.dish.source.store.CrashReportingStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CrashReportingController
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val store: CrashReportingStore,
        scope: CoroutineScope,
    ) : AbstractController<Boolean>(scope) {
        override fun upstream(): Flow<Boolean> = store.state

        // Process-scoped: do not cancel. Must propagate the switch's flips across activity restarts.
        override fun onStop(owner: LifecycleOwner) = Unit

        override fun apply(value: Boolean) {
            if (value) {
                ensureFirebaseInitialized()
            }
            if (FirebaseApp.getApps(context).isEmpty()) {
                if (value) {
                    Log.i(
                        TAG,
                        "Firebase not initialised (no google-services.json). Preference recorded but Crashlytics call skipped.",
                    )
                }
                return
            }
            val failure =
                runCatching {
                    FirebaseCrashlytics.getInstance().isCrashlyticsCollectionEnabled = value
                }.exceptionOrNull()
            if (failure != null) {
                Log.e(TAG, "Failed to apply Crashlytics collection=$value", failure)
            }
        }

        fun recordNonFatal(throwable: Throwable) {
            if (FirebaseApp.getApps(context).isEmpty()) return
            val failure =
                runCatching {
                    FirebaseCrashlytics.getInstance().recordException(throwable)
                }.exceptionOrNull()
            if (failure != null) {
                Log.e(TAG, "Failed to record a non-fatal", failure)
            }
        }

        private fun ensureFirebaseInitialized() {
            if (FirebaseApp.getApps(context).isNotEmpty()) return
            val failure = runCatching { FirebaseApp.initializeApp(context) }.exceptionOrNull()
            if (failure != null) {
                Log.e(TAG, "Failed to initialise Firebase on opt-in", failure)
            }
        }

        private companion object {
            const val TAG = "CrashReportingCtrl"
        }
    }
