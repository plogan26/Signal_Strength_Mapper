package com.signalmapper.app

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.AccessNetworkConstants
import android.telephony.CellSignalStrength
import android.telephony.CellSignalStrengthCdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthTdscdma
import android.telephony.CellSignalStrengthWcdma
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor

/**
 * Keeps [current] up to date with the SIM used for mobile data. Call everything on the main thread.
 *
 * READ_PHONE_STATE is not needed: the network type is worked out from which radios report a
 * signal, instead of from TelephonyManager.getDataNetworkType(), which would need it.
 */
class SignalReader(context: Context, private val onChanged: () -> Unit) {

    var current = SignalReading.NO_SERVICE
        private set

    private val telephony: TelephonyManager =
        context.getSystemService(TelephonyManager::class.java).let { tm ->
            val sub = SubscriptionManager.getDefaultDataSubscriptionId()
            if (sub == SubscriptionManager.INVALID_SUBSCRIPTION_ID) tm else tm.createForSubscriptionId(sub)
        }
    private val handler = Handler(Looper.getMainLooper())
    private val unregister = mutableListOf<() -> Unit>()
    private var strength: SignalStrength? = null
    private var service: ServiceState? = null

    // Android stops sending signal callbacks while the screen is off, but asking for the value
    // makes the modem refresh it. Without this, a phone in a pocket would log a stale signal.
    private val poll = object : Runnable {
        override fun run() {
            try {
                onStrength(telephony.signalStrength)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not poll the signal", e)
            }
            handler.postDelayed(this, Tuning.SIGNAL_POLL_MS)
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val main = Executor { handler.post(it) }
            register(StrengthCallback(::onStrength), main)
            register(ServiceCallback(::onService), main)
        } else {
            registerLegacy()
        }
        poll.run()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        unregister.forEach { it() }
        unregister.clear()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun register(callback: TelephonyCallback, executor: Executor) {
        try {
            telephony.registerTelephonyCallback(executor, callback)
            unregister += { telephony.unregisterTelephonyCallback(callback) }
        } catch (e: RuntimeException) { // no telephony, or a manufacturer that wants extra permissions
            Log.w(TAG, "Could not register ${callback.javaClass.simpleName}", e)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun registerLegacy() {
        val listener = object : PhoneStateListener() {
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) = onStrength(signalStrength)
            override fun onServiceStateChanged(serviceState: ServiceState?) = onService(serviceState)
        }
        telephony.listen(
            listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_SERVICE_STATE
        )
        unregister += { telephony.listen(listener, PhoneStateListener.LISTEN_NONE) }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class StrengthCallback(private val handle: (SignalStrength) -> Unit) :
        TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = handle(signalStrength)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class ServiceCallback(private val handle: (ServiceState) -> Unit) :
        TelephonyCallback(), TelephonyCallback.ServiceStateListener {
        override fun onServiceStateChanged(serviceState: ServiceState) = handle(serviceState)
    }

    private fun onStrength(value: SignalStrength?) {
        strength = value
        update()
    }

    private fun onService(value: ServiceState?) {
        service = value
        update()
    }

    private fun update() {
        val new = read()
        if (new != current) {
            current = new
            onChanged()
        }
    }

    private fun read(): SignalReading {
        if (service?.let(::isRegistered) == false) return SignalReading.NO_SERVICE
        val cells = strength?.cellSignalStrengths.orEmpty().filter { dbmOf(it) != null }
        val nr = cells.firstOrNull { it is CellSignalStrengthNr }
        val lte = cells.firstOrNull { it is CellSignalStrengthLte }

        // Same order as Android's own signal bars. On 5G NSA they follow the LTE anchor cell.
        val (cell, network) = when {
            nr != null && lte != null -> lte to "5G NSA"
            lte != null -> lte to "LTE"
            nr != null -> nr to "5G"
            else -> {
                val other = cells.firstOrNull { it is CellSignalStrengthCdma }
                    ?: cells.firstOrNull { it is CellSignalStrengthTdscdma || it is CellSignalStrengthWcdma }
                    ?: cells.firstOrNull { it is CellSignalStrengthGsm }
                    ?: return SignalReading.NO_SERVICE
                other to when (other) {
                    is CellSignalStrengthCdma -> "CDMA"
                    is CellSignalStrengthGsm -> "2G"
                    else -> "3G"
                }
            }
        }
        val carrier = telephony.networkOperatorName.orEmpty().ifBlank { telephony.simOperatorName.orEmpty() }
        return SignalReading(dbmOf(cell), cell.level.coerceIn(0, 4), network, carrier)
    }

    private fun dbmOf(cell: CellSignalStrength): Int? {
        val valid = -150..-20 // anything else is a "not available" marker
        return cell.dbm.takeIf { it in valid }
            ?: (cell as? CellSignalStrengthNr)?.csiRsrp?.takeIf { it in valid }
    }

    @Suppress("DEPRECATION") // the replacement for NetworkRegistrationInfo.isRegistered needs API 34
    private fun isRegistered(s: ServiceState): Boolean = when (s.state) {
        ServiceState.STATE_IN_SERVICE -> true
        ServiceState.STATE_POWER_OFF -> false
        // The state above is about voice; a data-only connection still counts as service.
        else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && s.networkRegistrationInfoList.any {
            it.transportType == AccessNetworkConstants.TRANSPORT_TYPE_WWAN && it.isRegistered
        }
    }

    private companion object {
        const val TAG = "SignalReader"
    }
}
