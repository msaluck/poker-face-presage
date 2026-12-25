package com.msaluck.pokerface

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.presagetech.smartspectra.ProcessingStatus
import com.presagetech.smartspectra.SmartSpectraSdk
import com.presagetech.smartspectra.proto.MetricsProto.ExpressionType
import com.presagetech.smartspectra.proto.MetricsProto.Metrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class Screen { CONSENT, SETUP, HOTSEAT, CARD, ANSWER, VOTE, REVEAL, SUMMARY, FINAL }

    private val sdk by lazy { SmartSpectraSdk.shared }
    private val engine = TellEngine()
    private var game: Game? = null
    private var screen = Screen.CONSENT

    // Session state
    private var sessionActive = false
    private var pausedMidTurn = false
    private var calibrated = false
    private var signalProfile: SignalProfile? = null
    private var modeNote: String? = null
    private var hotSeatJob: Job? = null
    private var answerJob: Job? = null
    private var answerStartMs = 0L
    private var answerEndMs = 0L

    // De-duplication of SDK samples (SDK timestamps, microseconds)
    private var lastPulseTs = Long.MIN_VALUE
    private var lastBreathTs = Long.MIN_VALUE
    private var lastBlinkTs = Long.MIN_VALUE
    private var lastTalkTs = Long.MIN_VALUE
    private var lastExprTs = Long.MIN_VALUE
    private var blinkingNow = false
    private var talkingNow = false

    private val votes = LinkedHashMap<String, Card>()
    private val playerNames = mutableListOf<String>()

    // Views
    private lateinit var cameraCard: MaterialCardView
    private lateinit var previewView: PreviewView
    private lateinit var validationHint: TextView
    private lateinit var liveSignals: TextView
    private lateinit var screens: Map<Screen, View>

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startSession() else toast(getString(R.string.camera_denied))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        sdk.config.apiKey = BuildConfig.SMARTSPECTRA_API_KEY
        sdk.config.imageOutputEnabled = false
        Readiness.apply(sdk, SignalProfile.FULL)

        cameraCard = findViewById(R.id.camera_card)
        previewView = findViewById(R.id.preview_view)
        validationHint = findViewById(R.id.validation_hint)
        liveSignals = findViewById(R.id.live_signals)
        sdk.config.previewSurfaceProvider = previewView.surfaceProvider

        screens = mapOf(
            Screen.CONSENT to findViewById(R.id.screen_consent),
            Screen.SETUP to findViewById(R.id.screen_setup),
            Screen.HOTSEAT to findViewById(R.id.screen_hotseat),
            Screen.CARD to findViewById(R.id.screen_card),
            Screen.ANSWER to findViewById(R.id.screen_answer),
            Screen.VOTE to findViewById(R.id.screen_vote),
            Screen.REVEAL to findViewById(R.id.screen_reveal),
            Screen.SUMMARY to findViewById(R.id.screen_summary),
            Screen.FINAL to findViewById(R.id.screen_final),
        )

        setupConsent()
        setupPlayers()
        setupHotSeat()
        setupCard()
        setupAnswer()
        findViewById<MaterialButton>(R.id.vote_reveal).setOnClickListener { reveal() }
        findViewById<MaterialButton>(R.id.reveal_next).setOnClickListener { afterReveal() }
        findViewById<MaterialButton>(R.id.summary_next).setOnClickListener { afterSummary() }
        findViewById<MaterialButton>(R.id.play_again).setOnClickListener { show(Screen.SETUP) }

        bindSdk()
        show(Screen.CONSENT)
    }

    // ---------------------------------------------------------------- SDK binding

    private fun bindSdk() {
        sdk.processingStatus.observe(this) { status ->
            findViewById<TextView>(R.id.rec_badge).visibility =
                if (status == ProcessingStatus.RUNNING) View.VISIBLE else View.INVISIBLE
            if (status != ProcessingStatus.RUNNING && status != ProcessingStatus.STARTING) {
                validationHint.visibility = View.GONE
            }
        }
        sdk.validationStatus.observe(this) { status ->
            // The SDK also sends a hint while everything is fine; only show real problems.
            val hint = if (status == null || status.code.name == "OK") "" else status.hint
            val running = sdk.processingStatus.value == ProcessingStatus.RUNNING ||
                sdk.processingStatus.value == ProcessingStatus.STARTING
            validationHint.text = hint
            validationHint.visibility = if (hint.isNotBlank() && running) View.VISIBLE else View.GONE
        }
        sdk.error.observe(this) { error ->
            if (error != null && sessionActive) {
                findViewById<TextView>(R.id.hotseat_status).text =
                    getString(R.string.sdk_error, error.message)
                toast(getString(R.string.sdk_error, error.message))
            }
        }
        // metricsFlow is lossless, so short blink events are not dropped.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                sdk.metricsFlow.collect { m ->
                    val metrics: Metrics? = m
                    if (metrics != null && sessionActive) ingest(metrics)
                }
            }
        }
    }

    private fun ingest(m: Metrics) {
        val now = SystemClock.elapsedRealtime()
        if (m.hasCardio()) {
            for (p in m.cardio.pulseRateList) {
                if (p.timestamp <= lastPulseTs || p.timestamp <= 0) continue
                lastPulseTs = p.timestamp
                if (p.value > 0f) engine.addPulse(now, p.value.toDouble())
            }
        }
        if (m.hasBreathing()) {
            for (b in m.breathing.rateList) {
                if (b.timestamp <= lastBreathTs || b.timestamp <= 0) continue
                lastBreathTs = b.timestamp
                if (b.value > 0f) engine.addBreathing(now, b.value.toDouble())
            }
        }
        if (m.hasFace()) {
            val face = m.face
            for (b in face.blinkingList) {
                if (b.timestamp <= lastBlinkTs) continue
                lastBlinkTs = b.timestamp
                blinkingNow = b.detected
                engine.addBlinkState(now, b.detected)
            }
            for (t in face.talkingList) {
                if (t.timestamp <= lastTalkTs) continue
                lastTalkTs = t.timestamp
                talkingNow = t.detected
            }
            for (e in face.expressionList) {
                if (e.timestamp <= lastExprTs || e.scoresCount == 0) continue
                lastExprTs = e.timestamp
                val neutral = e.scoresList.firstOrNull { it.type == ExpressionType.NEUTRAL }?.confidence ?: continue
                engine.addExpression(now, 1.0 - neutral / 100.0)
            }
        }
        renderLiveSignals()
    }

    private fun renderLiveSignals() {
        val parts = mutableListOf<String>()
        val now = SystemClock.elapsedRealtime()
        engine.latestPulse(now)?.let { parts += "❤️ ${it.roundToInt()} bpm" }
        engine.latestBreathing(now)?.let { parts += "🌬️ ${it.roundToInt()}/min" }
        parts += if (blinkingNow) "👁️ blink" else "👁️"
        if (talkingNow) parts += "🗣️"
        liveSignals.text = if (parts.size <= 1) getString(R.string.signals_waiting) else parts.joinToString("   ")
    }

    private fun startSession() {
        if (BuildConfig.SMARTSPECTRA_API_KEY.isBlank()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.missing_key_title)
                .setMessage(R.string.missing_key_body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            cameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        engine.reset()
        lastPulseTs = Long.MIN_VALUE; lastBreathTs = Long.MIN_VALUE
        lastBlinkTs = Long.MIN_VALUE; lastTalkTs = Long.MIN_VALUE; lastExprTs = Long.MIN_VALUE
        blinkingNow = false; talkingNow = false
        calibrated = false
        sdk.config.enableTelemetry = findViewById<MaterialSwitch>(R.id.telemetry_switch).isChecked

        sessionActive = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cameraCard.visibility = View.VISIBLE
        renderLiveSignals()

        hotSeatJob?.cancel()
        hotSeatJob = lifecycleScope.launch {
            try {
                if (!ensureSignalProfile()) return@launch
                sdk.start()
                runCalibration()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                findViewById<TextView>(R.id.hotseat_status).text =
                    getString(R.string.sdk_error, e.message ?: e.javaClass.simpleName)
                stopSession()
                renderHotSeatIdle()
            }
        }
        renderHotSeatRunning()
    }

    /**
     * First session of this app launch: ask the SDK whether this phone can keep up
     * with every signal, and fall back to lite mode if it cannot. Later sessions
     * reuse the answer. Returns false if the game cannot start.
     */
    private suspend fun ensureSignalProfile(): Boolean {
        signalProfile?.let { Readiness.apply(sdk, it); return true }
        val status = findViewById<TextView>(R.id.hotseat_status)
        findViewById<TextView>(R.id.calibration_prompt).setText(R.string.checking_device)
        val outcome = try {
            Readiness.choose(sdk)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The check itself failed; try the full signal set and let calibration show the truth.
            ReadinessOutcome.Go(SignalProfile.FULL, e.message)
        }
        return when (outcome) {
            is ReadinessOutcome.Stop -> {
                stopSession()
                renderHotSeatIdle()
                status.text = getString(R.string.device_blocked, outcome.reason)
                false
            }
            is ReadinessOutcome.Go -> {
                signalProfile = outcome.profile
                Readiness.apply(sdk, outcome.profile)
                modeNote = when (outcome.profile) {
                    SignalProfile.LITE -> getString(R.string.lite_mode_note)
                    SignalProfile.FULL -> null
                }
                modeNote?.let { toast(it) }
                if (outcome.note != null && outcome.profile == SignalProfile.FULL) {
                    status.text = getString(R.string.device_check_note, outcome.note)
                }
                true
            }
        }
    }

    private fun stopSession() {
        hotSeatJob?.cancel(); answerJob?.cancel()
        sessionActive = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cameraCard.visibility = View.GONE
        lifecycleScope.launch {
            when (sdk.processingStatus.value) {
                ProcessingStatus.RUNNING, ProcessingStatus.STARTING, ProcessingStatus.ERROR ->
                    runCatching { sdk.stop() }
                else -> Unit
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (sessionActive) {
            pausedMidTurn = true
            stopSession()
        }
    }

    override fun onResume() {
        super.onResume()
        if (pausedMidTurn) {
            pausedMidTurn = false
            game?.restartHotSeat()
            showHotSeat()
            toast(getString(R.string.paused_restart))
        }
    }

    // ---------------------------------------------------------------- Screens

    private fun show(s: Screen) {
        screen = s
        screens.forEach { (k, v) -> v.visibility = if (k == s) View.VISIBLE else View.GONE }
    }

    private fun setupConsent() {
        val check = findViewById<MaterialCheckBox>(R.id.consent_check)
        val cont = findViewById<MaterialButton>(R.id.consent_continue)
        check.setOnCheckedChangeListener { _, checked -> cont.isEnabled = checked }
        cont.setOnClickListener { show(Screen.SETUP) }
    }

    private fun setupPlayers() {
        val container = findViewById<LinearLayout>(R.id.player_inputs)
        fun addInput() {
            if (container.childCount >= 6) return
            val n = container.childCount + 1
            val layout = TextInputLayout(this).apply {
                hint = getString(R.string.player_hint, n)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (8 * resources.displayMetrics.density).toInt() }
            }
            val edit = TextInputEditText(layout.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                maxLines = 1
            }
            layout.addView(edit)
            container.addView(layout)
        }
        addInput(); addInput()
        findViewById<MaterialButton>(R.id.add_player).setOnClickListener { addInput() }

        findViewById<MaterialButton>(R.id.start_game).setOnClickListener {
            playerNames.clear()
            for (i in 0 until container.childCount) {
                val text = (container.getChildAt(i) as TextInputLayout).editText?.text?.toString()?.trim()
                if (!text.isNullOrEmpty()) playerNames += text
            }
            if (playerNames.isEmpty()) playerNames += getString(R.string.default_player, 1)
            // Make names unique so votes map cleanly.
            val seen = HashMap<String, Int>()
            val unique = playerNames.map { name ->
                val c = (seen[name] ?: 0) + 1; seen[name] = c
                if (c == 1) name else "$name $c"
            }
            val rounds = if (findViewById<MaterialButtonToggleGroup>(R.id.rounds_group)
                    .checkedButtonId == R.id.rounds_5) 5 else 3
            game = Game(unique.map { Player(it) }, rounds)
            showHotSeat()
        }
    }

    // --- Hot seat: warm-up and calibration

    private fun setupHotSeat() {
        findViewById<MaterialButton>(R.id.hotseat_action).setOnClickListener {
            when {
                !sessionActive -> startSession()
                calibrated -> dealCard()
                else -> { stopSession(); renderHotSeatIdle() }
            }
        }
    }

    private fun showHotSeat() {
        val g = game ?: return
        findViewById<TextView>(R.id.hotseat_title).text = getString(R.string.hotseat_title, g.hotSeat.name)
        findViewById<TextView>(R.id.hotseat_body).text = getString(R.string.hotseat_body)
        findViewById<TextView>(R.id.hotseat_status).text = ""
        renderHotSeatIdle()
        show(Screen.HOTSEAT)
    }

    private fun renderHotSeatIdle() {
        findViewById<TextView>(R.id.calibration_prompt).setText(R.string.calibration_idle)
        findViewById<LinearProgressIndicator>(R.id.calibration_progress).progress = 0
        findViewById<MaterialButton>(R.id.hotseat_action).setText(R.string.start_camera)
    }

    private fun renderHotSeatRunning() {
        findViewById<MaterialButton>(R.id.hotseat_action).setText(R.string.stop)
    }

    private suspend fun runCalibration() {
        val prompt = findViewById<TextView>(R.id.calibration_prompt)
        val status = findViewById<TextView>(R.id.hotseat_status)
        val progress = findViewById<LinearProgressIndicator>(R.id.calibration_progress)

        // Warm-up: wait for the first pulse estimate (or give up waiting after 25 s).
        prompt.setText(R.string.warming_up)
        val warmStart = SystemClock.elapsedRealtime()
        while (!engine.hasPulse && SystemClock.elapsedRealtime() - warmStart < WARMUP_MAX_MS) {
            val f = (SystemClock.elapsedRealtime() - warmStart).toFloat() / WARMUP_MAX_MS
            progress.progress = (f * 250).toInt()
            delay(200)
        }
        if (!engine.hasPulse) status.setText(R.string.no_signal_yet) else status.text = ""

        val tasks = Prompts.CALIBRATION
        for ((i, task) in tasks.withIndex()) {
            prompt.text = task
            status.text = getString(R.string.calibrating, i + 1, tasks.size)
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - start < CALIBRATION_STEP_MS) {
                val f = (i + (SystemClock.elapsedRealtime() - start).toFloat() / CALIBRATION_STEP_MS) / tasks.size
                progress.progress = 250 + (f * 750).toInt()
                delay(100)
            }
            engine.addBaselineWindow(start, SystemClock.elapsedRealtime())
        }
        progress.progress = 1000
        calibrated = true
        prompt.setText(R.string.calibration_done)
        status.text = modeNote.orEmpty()
        findViewById<MaterialButton>(R.id.hotseat_action).setText(R.string.begin_rounds)
    }

    // --- Secret card

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCard() {
        val card = findViewById<MaterialCardView>(R.id.secret_card)
        val text = findViewById<TextView>(R.id.secret_card_text)
        val ready = findViewById<MaterialButton>(R.id.card_ready)
        card.setOnTouchListener { _, ev ->
            val g = game ?: return@setOnTouchListener false
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    val truth = g.currentCard == Card.TRUTH
                    text.setText(if (truth) R.string.card_truth else R.string.card_bluff)
                    text.setTextColor(ContextCompat.getColor(this, R.color.text))
                    card.setCardBackgroundColor(ContextCompat.getColor(this, if (truth) R.color.truth else R.color.bluff))
                    ready.isEnabled = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hideCard()
            }
            true
        }
        ready.setOnClickListener { startAnswer() }
    }

    private fun hideCard() {
        findViewById<TextView>(R.id.secret_card_text).apply {
            setText(R.string.card_hold)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.gold))
        }
        findViewById<MaterialCardView>(R.id.secret_card)
            .setCardBackgroundColor(ContextCompat.getColor(this, R.color.card_back))
    }

    private fun dealCard() {
        val g = game ?: return
        g.dealRound()
        hideCard()
        findViewById<MaterialButton>(R.id.card_ready).isEnabled = false
        findViewById<TextView>(R.id.card_title).text =
            getString(R.string.card_title, g.roundIndex + 1, g.roundsPerPlayer, g.hotSeat.name)
        show(Screen.CARD)
    }

    // --- Answer with live tell meter

    private fun setupAnswer() {
        findViewById<MaterialButton>(R.id.answer_done).setOnClickListener { endAnswer() }
    }

    private fun startAnswer() {
        val g = game ?: return
        findViewById<TextView>(R.id.answer_prompt).text = g.currentPrompt
        val meter = findViewById<TellMeterView>(R.id.tell_meter)
        meter.setThreshold(g.phoneThreshold())
        meter.snapTo(0)
        val done = findViewById<MaterialButton>(R.id.answer_done)
        done.isEnabled = false
        val timer = findViewById<TextView>(R.id.answer_timer)
        show(Screen.ANSWER)

        answerStartMs = SystemClock.elapsedRealtime()
        answerJob?.cancel()
        answerJob = lifecycleScope.launch {
            while (isActive) {
                val elapsed = SystemClock.elapsedRealtime() - answerStartMs
                val left = ((ANSWER_MAX_MS - elapsed) / 1000).toInt().coerceAtLeast(0)
                timer.text = getString(R.string.answer_timer, left)
                if (elapsed >= ANSWER_MIN_MS) done.isEnabled = true
                meter.setValue(engine.live(answerStartMs, SystemClock.elapsedRealtime()).meter)
                if (elapsed >= ANSWER_MAX_MS) { endAnswer(); break }
                delay(250)
            }
        }
    }

    private fun endAnswer() {
        if (screen != Screen.ANSWER) return
        answerJob?.cancel()
        answerEndMs = SystemClock.elapsedRealtime()
        val g = game ?: return
        votes.clear()
        if (g.solo) { reveal(); return }

        findViewById<TextView>(R.id.vote_body).text = getString(R.string.vote_body, g.hotSeat.name)
        val rows = findViewById<LinearLayout>(R.id.vote_rows)
        rows.removeAllViews()
        val revealBtn = findViewById<MaterialButton>(R.id.vote_reveal)
        revealBtn.isEnabled = false
        for (voter in g.voters) rows.addView(voteRow(voter.name) { guess ->
            votes[voter.name] = guess
            revealBtn.isEnabled = votes.size == g.voters.size
        })
        show(Screen.VOTE)
    }

    private fun voteRow(name: String, onVote: (Card) -> Unit): View {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        row.addView(TextView(this).apply {
            text = name
            textSize = 17f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val group = MaterialButtonToggleGroup(this).apply { isSingleSelection = true }
        val truth = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            .apply { id = View.generateViewId(); setText(R.string.vote_truth) }
        val bluff = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            .apply { id = View.generateViewId(); setText(R.string.vote_bluff) }
        group.addView(truth); group.addView(bluff)
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) onVote(if (checkedId == truth.id) Card.TRUTH else Card.BLUFF)
        }
        row.addView(group)
        return row
    }

    // --- Reveal

    private fun reveal() {
        val g = game ?: return
        val reading = engine.score(answerStartMs, answerEndMs)
        val result = g.resolveRound(reading, votes.toMap())
        // The phone learns: revealed truths become extra calm reference windows.
        if (result.card == Card.TRUTH) engine.addBaselineWindow(answerStartMs, answerEndMs)

        val cardView = findViewById<TextView>(R.id.reveal_card)
        cardView.setText(if (result.card == Card.TRUTH) R.string.reveal_truth else R.string.reveal_bluff)
        cardView.setTextColor(ContextCompat.getColor(this,
            if (result.card == Card.TRUTH) R.color.truth else R.color.bluff))

        findViewById<TextView>(R.id.reveal_phone).text = getString(
            R.string.phone_says, result.phoneGuess.name, reading.meter, result.threshold,
            getString(if (result.phoneFooled) R.string.phone_wrong else R.string.phone_right),
        )
        findViewById<TellMeterView>(R.id.reveal_meter).apply {
            setThreshold(result.threshold); snapTo(0); setValue(reading.meter)
        }

        val lines = mutableListOf<String>()
        reading.topTell?.let { lines += getString(R.string.top_tell, it.channel.emoji, it.channel.label) }
            ?: run { lines += getString(R.string.no_tells) }
        reading.contributions.forEach { lines += describe(it) }
        if (votes.isNotEmpty()) {
            lines += ""
            votes.forEach { (name, guess) ->
                lines += "$name voted ${guess.name.lowercase()} " + if (guess == result.card) "✅" else "❌"
            }
        }
        findViewById<TextView>(R.id.reveal_breakdown).text = lines.joinToString("\n")
        findViewById<TextView>(R.id.reveal_points).text =
            getString(R.string.points_line, result.hotSeat.name, result.hotSeatPoints)
        findViewById<MaterialButton>(R.id.reveal_next)
            .setText(if (g.hotSeatFinished) R.string.see_summary else R.string.next_round)
        show(Screen.REVEAL)
    }

    private fun describe(c: TellEngine.Contribution): String {
        fun f(v: Double, dp: Int = 0) = String.format(Locale.US, "%.${dp}f", v)
        val sign = if (c.delta >= 0) "+" else ""
        val body = when (c.channel) {
            TellEngine.Channel.PULSE -> "${f(c.baseline)} → ${f(c.observed)} bpm ($sign${f(c.delta)})"
            TellEngine.Channel.BREATHING -> "${f(c.baseline, 1)} → ${f(c.observed, 1)} /min ($sign${f(c.delta, 1)})"
            TellEngine.Channel.BLINKS -> "${f(c.baseline)} → ${f(c.observed)} /min ($sign${f(c.delta)})"
            TellEngine.Channel.EXPRESSION -> "${f(c.baseline * 100)}% → ${f(c.observed * 100)}% non-neutral"
        }
        return "${c.channel.emoji} ${c.channel.label}: $body"
    }

    private fun afterReveal() {
        val g = game ?: return
        if (!g.hotSeatFinished) { dealCard(); return }
        stopSession()
        showSummary()
    }

    // --- Summary and final

    private fun showSummary() {
        val g = game ?: return
        val mine = g.resultsFor(g.hotSeat)
        val fooled = mine.count { it.phoneFooled }
        val truthAvg = mine.filter { it.card == Card.TRUTH }.map { it.reading.meter }.average()
        val bluffAvg = mine.filter { it.card == Card.BLUFF }.map { it.reading.meter }.average()
        val tell = mine.filter { it.card == Card.BLUFF }
            .flatMap { it.reading.contributions }
            .groupBy { it.channel }
            .mapValues { (_, list) -> list.map { it.z }.average() }
            .maxByOrNull { it.value }
            ?.takeIf { it.value > 0.5 }?.key

        val rating = when {
            fooled == mine.size -> "Stone-cold poker face 🗿"
            fooled * 2 >= mine.size -> "Smooth operator 😎"
            fooled > 0 -> "Readable, but dangerous 🤨"
            else -> "Open book 📖"
        }
        val body = buildString {
            appendLine("You fooled the phone $fooled of ${mine.size} times. $rating")
            appendLine()
            if (!truthAvg.isNaN()) appendLine("Average meter on truths: ${truthAvg.roundToInt()}")
            if (!bluffAvg.isNaN()) appendLine("Average meter on bluffs: ${bluffAvg.roundToInt()}")
            if (tell != null) appendLine("Your giveaway when bluffing: ${tell.emoji} ${tell.label}")
        }
        findViewById<TextView>(R.id.summary_title).text = getString(R.string.summary_title, g.hotSeat.name)
        findViewById<TextView>(R.id.summary_body).text = body.trim()
        findViewById<TextView>(R.id.summary_scores).text = scoreboard(g)
        findViewById<MaterialButton>(R.id.summary_next).text = if (g.gameFinished) {
            getString(R.string.final_results)
        } else {
            getString(R.string.next_player, g.players[g.hotSeatIndex + 1].name)
        }
        engine.reset()
        show(Screen.SUMMARY)
    }

    private fun afterSummary() {
        val g = game ?: return
        if (g.gameFinished) {
            val winner = g.players.maxBy { it.score }
            findViewById<TextView>(R.id.final_winner).text =
                getString(R.string.final_winner, winner.name, winner.score)
            findViewById<TextView>(R.id.final_scores).text = scoreboard(g)
            engine.reset()
            game = null
            show(Screen.FINAL)
        } else {
            g.nextHotSeat()
            showHotSeat()
        }
    }

    private fun scoreboard(g: Game): String =
        g.players.sortedByDescending { it.score }
            .mapIndexed { i, p -> "${i + 1}. ${p.name}: ${p.score}" }
            .joinToString("\n")

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val WARMUP_MAX_MS = 25_000L
        private const val CALIBRATION_STEP_MS = 10_000L
        private const val ANSWER_MIN_MS = 6_000L
        private const val ANSWER_MAX_MS = 20_000L
    }
}
