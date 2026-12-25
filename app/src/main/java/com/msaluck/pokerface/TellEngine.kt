package com.msaluck.pokerface

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns live SmartSpectra signals into a "tell meter".
 *
 * Important framing: this does NOT detect lies. It measures how far a player's
 * pulse, breathing, blinking and facial expression move away from *their own*
 * calm baseline while they answer. Arousal can come from lying, from excitement,
 * from embarrassment or from laughing. That ambiguity is the game.
 *
 * Pure Kotlin with no Android dependencies, so it can be unit tested on the JVM.
 * All times are in milliseconds on one monotonic clock (SystemClock.elapsedRealtime
 * in the app).
 */
class TellEngine {

    enum class Channel(val label: String, val emoji: String) {
        PULSE("Pulse", "❤️"),
        BREATHING("Breathing", "🌬️"),
        BLINKS("Blinks", "👁️"),
        EXPRESSION("Expression", "🎭"),
    }

    /** One channel's deviation from baseline for an answer window. */
    data class Contribution(
        val channel: Channel,
        val baseline: Double,
        val observed: Double,
        /** Standardised deviation, clipped to [0, MAX_Z]. */
        val z: Double,
    ) {
        val delta: Double get() = observed - baseline
    }

    data class Reading(
        /** 0..100: how far the player drifted from their calm self. */
        val meter: Int,
        val contributions: List<Contribution>,
    ) {
        val topTell: Contribution? get() = contributions.filter { it.z > 0.5 }.maxByOrNull { it.z }
    }

    private data class Sample(val tMs: Long, val value: Double)

    private val pulse = ArrayList<Sample>()
    private val breathing = ArrayList<Sample>()
    private val expression = ArrayList<Sample>()
    private val blinkEdges = ArrayList<Long>()
    private var blinkObserved = false
    private var lastBlinkState = false

    /** Calm reference windows: calibration plus answers later revealed as TRUTH. */
    private val baselineWindows = ArrayList<LongRange>()

    fun reset() {
        pulse.clear(); breathing.clear(); expression.clear(); blinkEdges.clear()
        baselineWindows.clear()
        blinkObserved = false
        lastBlinkState = false
    }

    // ---- ingestion -------------------------------------------------------------

    fun addPulse(tMs: Long, bpm: Double) {
        if (bpm in 35.0..200.0) pulse += Sample(tMs, bpm)
    }

    fun addBreathing(tMs: Long, rpm: Double) {
        // Below ~6/min is almost always a lost chest signal, not a real breathing rate.
        if (rpm in 6.0..45.0) breathing += Sample(tMs, rpm)
    }

    /** [nonNeutral] in 0..1: 1 - (neutral expression confidence). */
    fun addExpression(tMs: Long, nonNeutral: Double) {
        expression += Sample(tMs, nonNeutral.coerceIn(0.0, 1.0))
    }

    /** Feed every blink detection state; a false -> true edge counts as one blink. */
    fun addBlinkState(tMs: Long, detected: Boolean) {
        blinkObserved = true
        if (detected && !lastBlinkState) blinkEdges += tMs
        lastBlinkState = detected
    }

    val hasPulse: Boolean get() = pulse.isNotEmpty()
    /** Latest pulse, or null if the SDK has not updated it recently. */
    fun latestPulse(nowMs: Long): Double? = pulse.lastOrNull()?.takeIf { nowMs - it.tMs <= HOLD_MS }?.value
    fun latestBreathing(nowMs: Long): Double? = breathing.lastOrNull()?.takeIf { nowMs - it.tMs <= HOLD_MS }?.value

    // ---- baseline --------------------------------------------------------------

    fun addBaselineWindow(startMs: Long, endMs: Long) {
        if (endMs > startMs) baselineWindows += startMs..endMs
    }

    val hasBaseline: Boolean get() = baselineWindows.isNotEmpty()

    private data class Stat(val mean: Double, val sd: Double)

    private fun baselineStat(channel: Channel): Stat? {
        // One value per baseline window keeps every window equally weighted.
        val perWindow = baselineWindows.mapNotNull { w ->
            channelValue(channel, w.first, w.last, lagMs = 0)
        }
        if (perWindow.isEmpty()) return null
        val mean = perWindow.average()
        val sd = if (perWindow.size > 1) {
            sqrt(perWindow.sumOf { (it - mean) * (it - mean) } / (perWindow.size - 1))
        } else 0.0
        return Stat(mean, sd)
    }

    // ---- window features ---------------------------------------------------------

    /**
     * Value of a channel inside [startMs, endMs]. Pulse and breathing estimates
     * trail the body by a few seconds, so their window is extended by [lagMs].
     */
    private fun channelValue(channel: Channel, startMs: Long, endMs: Long, lagMs: Long): Double? =
        when (channel) {
            Channel.PULSE -> heldMean(pulse, startMs, endMs + lagMs)
            Channel.BREATHING -> heldMean(breathing, startMs, endMs + lagMs)
            Channel.EXPRESSION -> mean(expression, startMs, endMs)
            Channel.BLINKS -> {
                val durMin = (endMs - startMs) / 60_000.0
                if (!blinkObserved || durMin < 3.0 / 60.0) null
                else blinkEdges.count { it in startMs..endMs } / durMin
            }
        }

    /**
     * Pulse and breathing are slowly updated rate estimates: the SDK may publish a
     * new value only every few seconds. So the value in force when the window opens
     * (if it is recent) counts too, instead of requiring a fresh sample inside it.
     */
    private fun heldMean(series: List<Sample>, startMs: Long, endMs: Long): Double? {
        val before = series.lastOrNull { it.tMs < startMs }?.takeIf { startMs - it.tMs <= HOLD_MS }
        var sum = before?.value ?: 0.0
        var n = if (before != null) 1 else 0
        for (s in series) if (s.tMs in startMs..endMs) { sum += s.value; n++ }
        return if (n == 0) null else sum / n
    }

    private fun mean(series: List<Sample>, startMs: Long, endMs: Long): Double? {
        var sum = 0.0
        var n = 0
        for (s in series) if (s.tMs in startMs..endMs) { sum += s.value; n++ }
        return if (n == 0) null else sum / n
    }

    // ---- scoring -----------------------------------------------------------------

    /** Score an answer window against the player's baseline. */
    fun score(startMs: Long, endMs: Long, lagMs: Long = PHYSIO_LAG_MS): Reading {
        if (!hasBaseline) return Reading(0, emptyList())
        val contributions = Channel.entries.mapNotNull { ch ->
            val base = baselineStat(ch) ?: return@mapNotNull null
            val obs = channelValue(ch, startMs, endMs, lagMs) ?: return@mapNotNull null
            val spread = max(base.sd, FLOOR.getValue(ch))
            val raw = (obs - base.mean) / spread
            // Breathing tells go both ways (racing or held breath); the rest only count upward.
            val directional = if (ch == Channel.BREATHING) abs(raw) else max(raw, 0.0)
            Contribution(ch, base.mean, obs, min(directional, MAX_Z))
        }
        if (contributions.isEmpty()) return Reading(0, emptyList())
        val wSum = contributions.sumOf { WEIGHT.getValue(it.channel) }
        val weightedZ = contributions.sumOf { WEIGHT.getValue(it.channel) * it.z } / wSum
        val meter = (weightedZ / FULL_SCALE_Z * 100).toInt().coerceIn(0, 100)
        return Reading(meter, contributions)
    }

    /** Live meter over the trailing [windowMs], for on-screen feedback while answering. */
    /**
     * Live meter while answering: everything since the answer started. When the
     * answer ends, the final [score] covers the same window, so what players saw
     * on the gauge matches the reveal.
     */
    fun live(answerStartMs: Long, nowMs: Long): Reading =
        score(answerStartMs, nowMs, lagMs = 0)

    companion object {
        const val PHYSIO_LAG_MS = 4_000L
        /** How long a pulse/breathing estimate stays valid without an update. */
        const val HOLD_MS = 12_000L
        const val MAX_Z = 3.0
        /** Weighted z at which the meter reads 100. */
        const val FULL_SCALE_Z = 1.6

        /** Minimum spread per channel so a very steady baseline does not explode z-scores. */
        val FLOOR = mapOf(
            Channel.PULSE to 2.5,       // bpm
            Channel.BREATHING to 1.5,   // breaths / min
            Channel.BLINKS to 6.0,      // blinks / min
            Channel.EXPRESSION to 0.08, // non-neutral fraction
        )
        val WEIGHT = mapOf(
            Channel.PULSE to 0.35,
            Channel.BREATHING to 0.25,
            Channel.BLINKS to 0.20,
            Channel.EXPRESSION to 0.20,
        )
    }
}
