// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.system

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.bestEffort
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class BluetoothAdapterState {
    UNSUPPORTED,
    OFF,
    ON,
}

@Singleton
class BluetoothAdapterStateObserver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AbstractStateSource<BluetoothAdapterState>(BluetoothAdapterState.UNSUPPORTED) {
        @Volatile private var registered = false

        private inner class AdapterStateReceiver : BroadcastReceiver() {
            override fun onReceive(
                ctx: Context,
                intent: Intent,
            ) {
                if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                refresh()
            }
        }

        private val receiver = AdapterStateReceiver()

        init {
            setState(currentState())
        }

        override fun onStart(owner: LifecycleOwner) {
            if (registered) return
            refresh()
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            registered = true
        }

        override fun onStop(owner: LifecycleOwner) {
            if (!registered) return
            bestEffort { context.unregisterReceiver(receiver) }
            registered = false
        }

        /** Re-polls the Bluetooth adapter power state immediately. */
        fun refresh() {
            setState(currentState())
        }

        private fun currentState(): BluetoothAdapterState {
            val adapter = adapter() ?: return BluetoothAdapterState.UNSUPPORTED
            return if (adapter.isEnabled) BluetoothAdapterState.ON else BluetoothAdapterState.OFF
        }

        private fun adapter(): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    }
