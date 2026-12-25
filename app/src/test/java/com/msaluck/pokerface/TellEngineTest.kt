package com.msaluck.pokerface

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TellEngineTest {

    /** Feed one second-resolution stream of steady signals into [e] for [startMs, endMs). */
    private fun feed(e: TellEngine, startMs: Long, endMs: Long, pulse: Double, breath: Double,
                     blinksPerMin: Double, nonNeutral: Double) {
        var t = startMs
        val blinkEveryMs = if (blinksPerMin > 0) (60_000 / blinksPerMin).toLong() else Long.MAX_VALUE
        var nextBlink = startMs + blinkEveryMs / 2
        var nextRate = startMs
        while (t < endMs) {
            if (t >= nextRate) { e.addPulse(t, pulse); e.addBreathing(t, breath); nextRate += 1000 }
            e.addExpression(t, nonNeutral)
            val blink = t >= nextBlink && t < nextBlink + 100
            if (t >= nextBlink + 100) nextBlink += blinkEveryMs
            e.addBlinkState(t, blink)
            t += 33
        }
    }

    @Test
    fun calmAnswerScoresLow() {
        val e = TellEngine()
        feed(e, 0, 30_000, pulse = 70.0, breath = 14.0, blinksPerMin = 15.0, nonNeutral = 0.1)
        e.addBaselineWindow(0, 10_000); e.addBaselineWindow(10_000, 20_000); e.addBaselineWindow(20_000, 30_000)
        feed(e, 30_000, 50_000, pulse = 70.0, breath = 14.0, blinksPerMin = 15.0, nonNeutral = 0.1)
        val r = e.score(30_000, 45_000)
        assertTrue("calm meter should be low, was ${r.meter}", r.meter < 20)
    }

    @Test
    fun arousedAnswerScoresHigh() {
        val e = TellEngine()
        feed(e, 0, 30_000, pulse = 70.0, breath = 14.0, blinksPerMin = 15.0, nonNeutral = 0.1)
        e.addBaselineWindow(0, 15_000); e.addBaselineWindow(15_000, 30_000)
        feed(e, 30_000, 50_000, pulse = 82.0, breath = 19.0, blinksPerMin = 35.0, nonNeutral = 0.4)
        val r = e.score(30_000, 45_000)
        assertTrue("aroused meter should be high, was ${r.meter}", r.meter > 70)
        assertEquals(4, r.contributions.size)
    }

    @Test
    fun noBaselineMeansZero() {
        val e = TellEngine()
        feed(e, 0, 10_000, 90.0, 20.0, 30.0, 0.5)
        assertEquals(0, e.score(0, 10_000).meter)
    }

    @Test
    fun missingChannelsAreSkipped() {
        val e = TellEngine()
        for (t in 0L until 40_000L step 1000) e.addPulse(t, if (t < 20_000) 70.0 else 85.0)
        e.addBaselineWindow(0, 20_000)
        val r = e.score(20_000, 36_000)
        assertEquals(1, r.contributions.size)
        assertTrue(r.meter > 50)
    }

    @Test
    fun slowPulseUpdatesAreHeldIntoTheWindow() {
        val e = TellEngine()
        e.addPulse(1_000, 70.0); e.addPulse(9_000, 70.0)
        e.addBaselineWindow(0, 10_000)
        // Only one update arrives, shortly BEFORE the answer starts; it must still count.
        e.addPulse(19_000, 82.0)
        val r = e.score(20_000, 30_000, lagMs = 0)
        assertEquals(1, r.contributions.size)
        assertTrue(r.meter > 50)
        // ...but a value older than HOLD_MS is ignored.
        assertEquals(0, e.score(40_000, 50_000, lagMs = 0).contributions.size)
    }

    @Test
    fun liveMeterMatchesFinalScore() {
        val e = TellEngine()
        feed(e, 0, 30_000, pulse = 70.0, breath = 14.0, blinksPerMin = 15.0, nonNeutral = 0.1)
        e.addBaselineWindow(0, 30_000)
        feed(e, 30_000, 45_000, pulse = 80.0, breath = 18.0, blinksPerMin = 30.0, nonNeutral = 0.3)
        assertEquals(e.live(30_000, 45_000).meter, e.score(30_000, 45_000, lagMs = 0).meter)
    }

    @Test
    fun gameScoringAndAdaptiveThreshold() {
        val players = listOf(Player("A"), Player("B"))
        val g = Game(players, roundsPerPlayer = 2, random = Random(1))
        g.dealRound()
        val first = g.currentCard
        g.resolveRound(TellEngine.Reading(if (first == Card.BLUFF) 80 else 10, emptyList()),
            mapOf("B" to Card.TRUTH))
        g.dealRound()
        // Second card must be the other kind, so the phone has seen both.
        assertTrue(g.currentCard != first)
        g.resolveRound(TellEngine.Reading(if (g.currentCard == Card.BLUFF) 80 else 10, emptyList()),
            mapOf("B" to Card.TRUTH))
        assertEquals(45, g.phoneThreshold())
        assertTrue(g.hotSeatFinished)
        // B guessed TRUTH twice: right once, wrong once. A fooled B once, never fooled the phone.
        assertEquals(1, players[1].score)
        assertEquals(1, players[0].score)
    }
}
