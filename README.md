# Stardive for Android

Tell your phone what to do, and watch it happen, with the model running on the phone itself.

This is an Android port of [Stardive](https://github.com/DanielOu1208/stardive). The agent loop, the action-line format, the streaming parser, the risk countdown and the screen-trust rules are translated from Stardive's Swift `Core/`. The parts that were tied to iOS or to hosted services are replaced:

| Stardive (iOS) | This port |
|---|---|
| iCTRL runner, started from a Mac over USB | `StardiveAccessibilityService`, on the phone, no computer |
| `RunnerClient` (screen reading, taps) | `AccessibilityPhoneControl` + `AndroidElementList` |
| Soniox streaming speech | `AndroidSpeech` (on-device `SpeechRecognizer`, partial results) |
| DeepSeek / GPT through OpenRouter | `GemmaActionModel` on LiteRT-LM, the runtime behind Google AI Edge Gallery |
| Dynamic Island Live Activity | `StatusOverlay`, an accessibility overlay pill with Stop and Cancel |
| API keys in the Keychain | None. Nothing leaves the phone, except speech if your phone has no on-device recognizer |

## What carries over unchanged

- **Starts before you finish.** A turn begins two words into your sentence. Opening an app or tapping a control runs at once; typing, Enter, answers and anything risky wait for the whole sentence.
- **Acts as the answer streams.** Each action line runs as soon as it is complete.
- **Taps together.** Consecutive taps of one reply go to the screen as one gesture with staggered strokes.
- **Interruptible.** New speech cancels the model and anything queued. "Stop", "home", "back", "scroll down" and "scroll up" never wait for a model. ("Back" is new: Android has a universal Back, iOS doesn't.)
- **A countdown before anything risky.** Sending, posting, paying and deleting wait three seconds, with Cancel in the overlay. The same word lists decide it; resource ids like `send_button` are split into words too.
- **Corrections.** Within five seconds of a task, "no, Settings" corrects it with the history kept.

## Building

You need Android Studio (a recent stable), an Android 12+ phone with an arm64 CPU, and about 3 to 6 GB free for a model. A phone with a recent GPU makes a large difference.

1. Open this folder in Android Studio. Let it create the Gradle wrapper and upgrade plugin versions if it offers to.
2. Change `applicationId` in `app/build.gradle.kts` to your own.
3. Run the `app` configuration on your phone.

`./gradlew test` runs the ported unit tests (action lines, parser, risk gate, local commands) on your computer without a phone.

## Getting a model

Use any `.litertlm` model that Google AI Edge Gallery runs, from [huggingface.co/litert-community](https://huggingface.co/litert-community). Gemma models ask you to accept Google's licence on Hugging Face first.

- **A multimodal Gemma (Gemma 4, or Gemma 3n)** can read the screenshot as well as the element list. Pick the smallest variant the Gallery lists for phones to start with.
- **A text-only model** works too: turn off "Send screenshots". The model then sees only the numbered element list, which is enough for most apps and much faster.

Put the file on the phone in either way:

```sh
adb push gemma.litertlm /sdcard/Android/data/<your applicationId>/files/models/
```

or download it on the phone and use "Add a model file" in the app, which copies it into the same folder.

## Running

1. Open Stardive and tap **Turn on Stardive in Accessibility settings**. Find Stardive under Downloaded apps or Installed services and turn it on. Read the warning; it is accurate.
2. Choose your model, and whether to send screenshots and use the GPU.
3. Tap **Talk** and allow the microphone and notifications. Loading the model takes a few seconds the first time.
4. Leave the app and speak: "open the calculator and multiply twelve by twelve".

The overlay at the top shows what was heard, what is happening, a Stop button, and Cancel during a countdown. End the session from the notification or the app.

## How it works

Speech arrives as partial transcripts from `AndroidSpeech`. `AgentLoop` reads the screen through `AccessibilityPhoneControl`: the accessibility tree becomes a numbered list such as `12 Button "Send" at 360,812`, in dp, which is the same scale as the iPhone points the prompt was designed for, plus an optional screenshot at one pixel per dp. `GemmaActionModel` runs a fresh LiteRT-LM conversation for each request, with the system prompt from `ActionPrompt` and near-greedy sampling, and its streamed reply goes through `ActionLineParser`. Actions run as their lines complete, as described in `AgentLoop.kt`.

| Folder | What's in it |
|---|---|
| `protocol/` | The shared contract (`Action`, `Observation`, `PhoneControl`, `ActionModel`) |
| `actions/` | The prompt, the line format and the streaming parser |
| `agent/` | The turn logic: early start, interruption, screen trust, the risk check |
| `phone/` | The accessibility service, element list, gestures, app launching, overlay |
| `model/` | LiteRT-LM model loading and the model folder |
| `speech/` | Continuous recognition with partials |
| `app/` | The setup screen and the foreground session service |

## Expect these differences from the iOS version

**Speed.** The iOS version's first action arrives 0.3 to 0.5 s after asking a fast hosted model. On a phone, prefill dominates: every element of the list and every screenshot costs time on every step. Turning off screenshots is the biggest single speed-up. `AgentLoopConfig` also spends fewer model calls on half a sentence (`maxEarlyModelCalls = 2`) because each one takes seconds.

**Accuracy.** A small on-device model is weaker than the large hosted ones, especially on long tasks. The prompt adds a short worked example for that reason. If a model often writes prose instead of action lines, try a larger variant.

**Keypads.** Android keypads are ordinary buttons, so `AndroidElementList` marks a grid of nine or more same-sized short-labelled buttons as `Key`. That keeps Calculator's "delete" from triggering the countdown and lets a whole calculation run from one look.

## Things to check first

This port was written without access to an Android toolchain, so it has not been compiled or run yet. Expect a round of build fixes. The places most likely to need one:

- **LiteRT-LM parameter names.** `EngineConfig(maxNumTokens = …, visionBackend = …, cacheDir = …)`, `SamplerConfig(…)` and `Content.ImageBytes` follow Google's LiteRT-LM Android guide; check them against the version Gradle resolves, then pin it in place of `latest.release`. Also check whether streamed `Message` chunks are deltas; `GemmaActionModel` handles either, but reads text through `toString()`.
- **Gesture timing.** Staggered strokes in one gesture are fast, but a few apps debounce taps. Raise `TAP_SPACING_MS` in `AccessibilityPhoneControl` if keys get missed.
- **Speech restarts.** Some phones beep each time the recognizer restarts, and some ignore the silence-length hints.

## Privacy and safety

- A model decides the taps. It can do anything you can do by touching the phone, it makes mistakes, and text on screen can mislead it. The countdown is a check on control names, not a guarantee. Don't leave it unattended.
- What leaves the phone: nothing, when your phone has on-device speech recognition (most recent Pixels and Samsungs). Otherwise speech goes to your phone's recognition service.
- The accessibility service can read and control everything on screen. Turn it off when you are not using Stardive.

## Known limits

- Google Play restricts accessibility services in apps that are not accessibility tools, so install this yourself rather than publishing it as is.
- Secure screens (banking apps, password fields, the lock screen) can't be captured; the model then sees the element list only, which may be empty.
- Everything it hears is an instruction, so people talking nearby will interrupt it.
- `say` answers appear in the overlay only; there is no spoken output yet.

## Ideas for next steps

- A fast path through FunctionGemma 270M (the Gallery's Mobile Actions model) for one-step commands like "turn on the flashlight".
- An optional hosted fallback model, like `FallbackActionModel` on iOS, for tasks the local model fails.
- Spoken answers with `TextToSpeech`, muting the recognizer while it speaks.
- Porting `TaskMetrics` and the timing tools.

## License

Apache License 2.0, as for Stardive. See `LICENSE` and `NOTICE`.
