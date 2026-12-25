# Poker Face 🃏

**A bluffing party game where your own body is the opponent.**

A secret card tells you to answer a question with the **truth** or a **bluff**. Your friends vote. Then the phone votes too, using the **Presage SmartSpectra SDK** to read your pulse, breathing, blinks and facial expression through the front camera, live and on the device.

The twist is that the tell meter stays on screen while you talk. You can watch your own pulse give you away, and the game is to keep a poker face anyway.

> **Poker Face is a game, not a lie detector.** Changes in pulse and breathing show arousal, not deception. You might be nervous, excited, embarrassed or trying not to laugh. The meter only measures how far you've drifted from *your own* calm baseline. That ambiguity is what makes the game fun.

Built for the [DEV × Presage SmartSpectra SDK Challenge, Round Two](https://dev.to/challenges/presage-2026-12-09).

---

## How a game works

1. **Consent screen.** Every player agrees to be measured during their turn. SDK diagnostics are off by default.
2. **Hot seat.** One player sits facing the phone on a stand. The camera starts, and a red **REC** badge stays visible the whole time it runs.
3. **Calibration (~30 s).** The player does three truthful tasks, such as counting aloud and describing the room. This records their personal baseline for each signal.
4. **Secret card.** Everyone else looks away. The player presses and holds the card to see **TRUTH** or **BLUFF**.
5. **Answer (6–20 s).** The player answers an open prompt ("Describe the last thing you cooked") honestly or with a made-up story. A **live tell meter** shows how far their signals are moving from baseline.
6. **Vote.** The other players vote truth or bluff. Solo mode skips this step.
7. **Reveal.** The card is shown and the phone gives its guess, with a breakdown such as "❤️ Pulse 71 → 80 bpm (+9)".
8. **The phone learns.** Each revealed truth is added to the player's calm baseline. Once the phone has seen at least one truth and one bluff, its decision threshold moves to sit between them.
9. After every player's turn, the scoreboard and each player's biggest giveaway are shown.

**Scoring:** the hot-seat player gets **+1** for each human fooled and **+2** for fooling the phone. Voters get **+1** for each correct guess.

## Presage signals used

| Signal | SDK source | How the game uses it |
|---|---|---|
| Pulse rate | `metrics.cardio.pulseRateList` | Mean during the answer (plus 4 s for physiological lag) vs. baseline |
| Breathing rate | `metrics.breathing.rateList` | Deviation in either direction (racing or held breath) |
| Blinking | `metrics.face.blinkingList` | Blink edges → blinks per minute vs. baseline |
| Expressions | `metrics.face.expressionList` | 1 − neutral confidence ("non-neutral" share) |
| Talking | `metrics.face.talkingList` | Live 🗣️ indicator |
| Validation hints | `sdk.validationStatus` | On-screen guidance ("Too dark", "No face found") |

### Works on older phones too

Before the first measurement, Poker Face runs the SDK's **Device Readiness** check (`sdk.checkDeviceReadiness()`) with every signal enabled:

- **Ready:** full mode (pulse, breathing, blinks, talking, expressions).
- **Limited:** it switches to **lite mode** (pulse, breathing, blinks, talking, without expressions or face landmarks) and checks again, so slower phones like a 2019 Galaxy S10+ stay playable.
- **Blocked:** it shows the SDK's reason (for example a missing permission or an invalid key) instead of starting.
- **Inconclusive:** it tries full mode and lets calibration show how well it works.

The check runs once per app launch. Only pulse rate is requested from the cardio bundle, because the pressure trace and HRV aren't used.

Each channel becomes a z-score against the player's own baseline (with a minimum spread so a very steady baseline doesn't exaggerate small changes). The scores are clipped and combined with weights: pulse 0.35, breathing 0.25, blinks 0.20, expression 0.20. Missing channels are skipped. See [`TellEngine.kt`](app/src/main/java/com/msaluck/pokerface/TellEngine.kt). It is pure Kotlin and covered by JVM unit tests.

## Consent and data handling

- **Consent first.** The game can't start until the players confirm that everyone agrees to be measured. The camera runs only during a player's hot-seat turn, never in the background. A red REC badge is visible whenever it is measuring, and **Stop** or leaving the app ends the measurement immediately.
- **On-device processing.** The SmartSpectra SDK computes the signals on the phone. Poker Face never records, saves or uploads video, images or vital signs.
- **No storage.** Readings exist only in memory for the current game. They're cleared after each player's turn summary and at the end of the game. There is no database, no file storage and no analytics. `android:allowBackup` is off.
- **No sharing.** The app sends nothing to any server. It uses no AI or LLM service, and the SDK's LLM Insights feature is not used.
- **SDK network use and telemetry.** The SDK needs internet access to authenticate the API key. Presage's SDK telemetry sends session summaries and device-readiness diagnostics such as device model, frame-rate statistics and error codes, but no video or measured vital signs, per [Presage's telemetry docs](https://presagetech.com/docs/smartspectra-sdk/telemetry-and-privacy). Those reports are tied to the app's account, so they are not anonymous. Poker Face sets `enableTelemetry = false` unless the players turn on the switch on the consent screen.
- **Not a health or lie-detection tool.** The app makes no diagnosis, treatment or medical claims and offers no medical decision support. It does not claim to detect lies. The meter only shows relative change from a person's own baseline, for entertainment.

## Build and run

Requirements: Android Studio (or JDK 17 + Android SDK 36) and an Android 9+ phone with a front camera.

1. Get a SmartSpectra API key at <https://physiology.presagetech.com/auth/register>.
2. Create `local.properties` in the project root. It is git-ignored.
   ```properties
   sdk.dir=/path/to/Android/Sdk
   smartspectra.apiKey=YOUR_API_KEY
   ```
   You can also export `SMARTSPECTRA_API_KEY=...` before building.
3. Build and install:
   ```bash
   ./gradlew installDebug        # or: ./gradlew assembleDebug
   ./gradlew test                # tell-engine and scoring unit tests
   ```

**Tips for a good reading:** use bright, even light from the front, put the phone on a stand at eye level about an arm's length away, keep your face and upper chest in frame, sit still, and avoid flickering screens behind you.

## Project structure

```
app/src/main/java/com/msaluck/pokerface/
  MainActivity.kt    SDK lifecycle, metric ingestion, screens
  Readiness.kt       device readiness check, full vs. lite signal set
  TellEngine.kt      baseline + per-answer scoring (pure Kotlin)
  Game.kt            cards, rounds, votes, scoring, adaptive threshold
  Prompts.kt         calibration tasks and answer prompts
  TellMeterView.kt   animated gauge
```

Tech: Kotlin, Android Views + Material 3, CameraX preview, SmartSpectra SDK 3.5.0, minSdk 28, targetSdk 36.

## License

MIT for this project's code. The SmartSpectra SDK is governed by Presage's own terms.
