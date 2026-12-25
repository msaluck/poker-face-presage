package com.msaluck.pokerface

import com.presagetech.smartspectra.SmartSpectraConfig
import com.presagetech.smartspectra.SmartSpectraSdk
import com.presagetech.smartspectra.readiness.DeviceReadinessVerdict

/** Which signals the game asks the SDK for. */
enum class SignalProfile {
    /** Pulse, breathing, blinks, talking, expressions (+ landmarks they rely on). */
    FULL,

    /** For slower phones: pulse, breathing, blinks, talking. No expressions/landmarks. */
    LITE,
}

sealed class ReadinessOutcome {
    /** Play with [profile]. [note] is a message worth showing the players, if any. */
    data class Go(val profile: SignalProfile, val note: String?) : ReadinessOutcome()

    /** Cannot play (missing permission, bad API key, ...). [reason] comes from the SDK. */
    data class Stop(val reason: String) : ReadinessOutcome()
}

/**
 * Uses the SDK's Device Readiness check to pick the richest signal set this phone
 * can sustain. Runs once per app launch, before the first measurement.
 */
object Readiness {

    // Metric types are matched by name so this file needs no extra SDK imports.
    private val LITE_FACE = setOf("BLINKING", "TALKING")

    fun metricsFor(profile: SignalProfile) = buildList {
        addAll(SmartSpectraConfig.breathingMetrics)
        // Only pulse rate is used; skipping the pressure trace and HRV saves work.
        addAll(SmartSpectraConfig.cardioMetrics.filter { it.name == "PULSE_RATE" })
        when (profile) {
            SignalProfile.FULL -> addAll(SmartSpectraConfig.faceMetrics)
            SignalProfile.LITE -> addAll(SmartSpectraConfig.faceMetrics.filter { it.name in LITE_FACE })
        }
    }

    fun apply(sdk: SmartSpectraSdk, profile: SignalProfile) {
        sdk.config.requestedMetrics = metricsFor(profile)
    }

    /** Call with camera permission granted and the SDK not running. */
    suspend fun choose(sdk: SmartSpectraSdk): ReadinessOutcome {
        apply(sdk, SignalProfile.FULL)
        val full = sdk.checkDeviceReadiness()
        when (full.verdict) {
            DeviceReadinessVerdict.READY -> return ReadinessOutcome.Go(SignalProfile.FULL, null)
            DeviceReadinessVerdict.BLOCKED -> return ReadinessOutcome.Stop(full.reason)
            // Could not tell (often a network hiccup): try the full set and let calibration show.
            DeviceReadinessVerdict.INCONCLUSIVE -> return ReadinessOutcome.Go(SignalProfile.FULL, full.reason)
            DeviceReadinessVerdict.LIMITED -> Unit
        }

        apply(sdk, SignalProfile.LITE)
        val lite = sdk.checkDeviceReadiness()
        return when (lite.verdict) {
            DeviceReadinessVerdict.BLOCKED -> ReadinessOutcome.Stop(lite.reason)
            DeviceReadinessVerdict.READY -> ReadinessOutcome.Go(SignalProfile.LITE, null)
            // Still limited or unclear: lite is the lightest set that keeps the game playable.
            else -> ReadinessOutcome.Go(SignalProfile.LITE, lite.reason)
        }
    }
}
