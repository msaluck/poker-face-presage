package com.msaluck.pokerface

import kotlin.random.Random

enum class Card { TRUTH, BLUFF }

class Player(val name: String) {
    var score: Int = 0
}

/** Everything that happened in one answer. */
data class RoundResult(
    val hotSeat: Player,
    val prompt: String,
    val card: Card,
    val reading: TellEngine.Reading,
    val threshold: Int,
    val phoneGuess: Card,
    /** Voter name -> guess. Empty in solo mode. */
    val votes: Map<String, Card>,
    val hotSeatPoints: Int,
) {
    val phoneFooled: Boolean get() = phoneGuess != card
    val humansFooled: Int get() = votes.values.count { it != card }
}

/**
 * Game rules (pure Kotlin, unit-testable):
 *  - Each player takes the hot seat for [roundsPerPlayer] answers.
 *  - A secret card says TRUTH or BLUFF. The hot-seat player answers the prompt
 *    honestly or invents a convincing fake answer.
 *  - Other players vote; then the phone votes using the tell meter.
 *  - Hot seat: +1 per human fooled, +2 for fooling the phone.
 *  - Voters: +1 for a correct guess.
 */
class Game(
    val players: List<Player>,
    val roundsPerPlayer: Int,
    private val random: Random = Random.Default,
) {
    val solo: Boolean get() = players.size == 1

    var hotSeatIndex = 0
        private set
    var roundIndex = 0
        private set

    val hotSeat: Player get() = players[hotSeatIndex]
    val voters: List<Player> get() = players.filter { it !== hotSeat }

    private val deck = Prompts.ANSWER.shuffled(random).toMutableList()
    private val history = ArrayList<RoundResult>()
    val results: List<RoundResult> get() = history

    var currentCard: Card = Card.TRUTH
        private set
    var currentPrompt: String = ""
        private set

    fun dealRound() {
        // Guarantee at least one of each card per player so the phone can learn both.
        val mine = history.filter { it.hotSeat === hotSeat }
        val remaining = roundsPerPlayer - roundIndex
        currentCard = when {
            remaining == 1 && mine.none { it.card == Card.BLUFF } -> Card.BLUFF
            remaining == 1 && mine.none { it.card == Card.TRUTH } -> Card.TRUTH
            else -> if (random.nextBoolean()) Card.BLUFF else Card.TRUTH
        }
        if (deck.isEmpty()) deck += Prompts.ANSWER.shuffled(random)
        currentPrompt = deck.removeAt(0)
    }

    /**
     * The phone's decision threshold adapts to this player: once both a truth and
     * a bluff have been revealed, it sits halfway between their average meters.
     */
    fun phoneThreshold(): Int {
        val mine = history.filter { it.hotSeat === hotSeat }
        val truths = mine.filter { it.card == Card.TRUTH }.map { it.reading.meter }
        val bluffs = mine.filter { it.card == Card.BLUFF }.map { it.reading.meter }
        if (truths.isEmpty() || bluffs.isEmpty()) return DEFAULT_THRESHOLD
        val mid = (truths.average() + bluffs.average()) / 2
        // If bluffs looked calmer than truths, this player is a natural; stay at default.
        return if (bluffs.average() > truths.average()) mid.toInt().coerceIn(15, 85) else DEFAULT_THRESHOLD
    }

    fun resolveRound(reading: TellEngine.Reading, votes: Map<String, Card>): RoundResult {
        val threshold = phoneThreshold()
        val phoneGuess = if (reading.meter >= threshold) Card.BLUFF else Card.TRUTH
        var points = votes.values.count { it != currentCard }
        if (phoneGuess != currentCard) points += 2
        hotSeat.score += points
        votes.forEach { (name, guess) ->
            if (guess == currentCard) players.first { it.name == name }.score += 1
        }
        val result = RoundResult(hotSeat, currentPrompt, currentCard, reading, threshold, phoneGuess, votes, points)
        history += result
        roundIndex++
        return result
    }

    val hotSeatFinished: Boolean get() = roundIndex >= roundsPerPlayer
    val gameFinished: Boolean get() = hotSeatFinished && hotSeatIndex == players.lastIndex

    fun nextHotSeat() {
        hotSeatIndex++
        roundIndex = 0
    }

    /** Restart the current player's turn (e.g. after the app was paused). */
    fun restartHotSeat() {
        val mine = history.filter { it.hotSeat === hotSeat }
        mine.forEach { r ->
            hotSeat.score -= r.hotSeatPoints
            r.votes.forEach { (name, guess) ->
                if (guess == r.card) players.first { it.name == name }.score -= 1
            }
        }
        history.removeAll(mine.toSet())
        roundIndex = 0
    }

    fun resultsFor(player: Player): List<RoundResult> = history.filter { it.hotSeat === player }

    companion object {
        const val DEFAULT_THRESHOLD = 50
    }
}
