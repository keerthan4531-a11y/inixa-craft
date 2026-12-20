# Skyfall — an on-device Android agent (Freefall-style, pure Kotlin + XML)

Skyfall is the Android answer to **Freefall / OpenAI Skydive**: you say what you
want, it looks at the screen, plans command lines, and taps/types/swipes the
phone for you. Everything runs **on the phone** — there is no Skyfall backend.
The app calls your model endpoints **directly** (the same working endpoints
from your `direct-gateway.ts` list) and the agent loop lives in the app itself.

```
┌────────────────────────── your phone ──────────────────────────┐
│  MainActivity (XML UI) ─ chat, mode chip, push-to-talk mic      │
│        │ task                                                  │
│  AgentRuntime (the brain, in-app)                              │
│   per turn: MediaProjection frame ──► LlmClient ──► endpoint    │
│             (JPEG base64, 0-1000 grid)   │ SSE stream           │
│                                          ▼                      │
│             LineParser → SafetyGate → AccessibilityService      │
│             (tap/type/scroll/open …)  → results fed back        │
│        │                                                        │
│  Foreground services keep capture + loop alive in background    │
└─────────────────────────────────────────────────────────────────┘
         │ HTTPS + SSE, straight from the handset
         ▼
  chatgpt-proxy · begamob · chatgai · minimax · amazon-ergo · ovh ·
  pollinations · vireonix · scoutcode · toolxz · veoaifree
```

## What maps to what (Freefall → Skyfall)

| Freefall (desktop)                    | Skyfall (Android)                                   |
|---------------------------------------|-----------------------------------------------------|
| Python brain, local WebSocket server  | `AgentRuntime` — coroutine loop inside the app      |
| Swift/Rust client                     | Kotlin + XML (`MainActivity`, `ChatAdapter`)        |
| Screen frames (JPEG over WS)          | `ScreenCapture` — MediaProjection → ImageReader     |
| Mouse / keyboard executor             | `SkyfallAccessibility` — gestures, SET_TEXT, globals|
| `commands.py` line grammar (0-1000)   | `LineParser` + `Command` (tap/swipe/type/press/…)   |
| Safety gate (deny/confirm/floor)      | `SafetyGate` (newline typing, links, risky labels)  |
| Dry-run / Drive / Guide modes         | Same three, mode chip cycles them                   |
| Providers (OpenAI, Anthropic, …)      | `EndpointCatalog` + `LlmClient` (your direct endpoints) |
| Push-to-talk voice                    | `VoiceInput` (SpeechRecognizer) + `Speaker` (TTS)   |
| Esc twice kill switch                 | Stop button + notification action                   |

## Project layout (multiple files, one concern each)

```
skyfall/
├── settings.gradle.kts · build.gradle.kts · gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts · proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/skyfall/agent/
        │   ├── SkyfallApp.kt                 # application singletons
        │   ├── agent/
        │   │   ├── AgentRuntime.kt           # the brain loop (stream → line → act → feed back)
        │   │   ├── AgentService.kt           # FGS keeping the loop alive
        │   │   ├── Command.kt                # command types + describe()
        │   │   ├── LineParser.kt             # line grammar (Freefall commands.py port)
        │   │   ├── SafetyGate.kt             # allow / confirm / deny
        │   │   ├── PromptBuilder.kt          # system prompt per mode + device line
        │   │   └── ConfirmReceiver.kt        # Approve/Deny notification + StopReceiver
        │   ├── net/
        │   │   ├── EndpointCatalog.kt        # every direct endpoint + model list
        │   │   ├── LlmClient.kt              # OkHttp, headers, nonce, OpenAI JSON body
        │   │   └── Sse.kt                    # SSE / JSON response → text deltas
        │   ├── screen/
        │   │   ├── ScreenCapture.kt          # projection, frame → base64, crop for inspect
        │   │   └── ScreenCaptureService.kt   # FGS type mediaProjection
        │   ├── a11y/SkyfallAccessibility.kt  # executor: gestures, typing, open app
        │   ├── voice/
        │   │   ├── VoiceInput.kt             # push-to-talk STT
        │   │   └── Speaker.kt                # TTS for say "…"
        │   ├── data/SettingsStore.kt         # provider/model/key/mode prefs
        │   └── ui/
        │       ├── MainActivity.kt           # chat screen, chips, mic, send/stop
        │       ├── SettingsActivity.kt       # endpoint/model picker + test button
        │       └── ChatAdapter.kt            # user/agent/log/error bubbles
        └── res/  (layouts · values · drawable · menu · xml/a11y_service_config)
```

## Build & run

1. Open `skyfall/` in **Android Studio** (Ladybug+ / AGP 8.7, Kotlin 2.0,
   compileSdk 35, minSdk 26). Sync → Run.
   CLI: `gradle wrapper && ./gradlew assembleDebug` (wrapper jar is not
   committed; Android Studio generates it on first sync).
2. In the app: **Settings** → pick endpoint + model (API key only for OVH).
   Use **Test connection** — it must print `OK`.
3. Tap **SCREEN** → grant screen capture.
4. Menu → **Accessibility settings** → enable **Skyfall**.
5. Type a task (or hold the mic) → Send. Mode starts in **DRY-RUN**:
   nothing is touched; the log shows `DRY-RUN tap 500 800`. Switch the
   mode chip to **DRIVE** when you trust it. **GUIDE** never acts — it
   only answers (`say "…"`).

## Direct endpoints shipped

Working out of the box (plain OpenAI JSON + SSE):

| Endpoint | Models |
|---|---|
| ChatGPT Proxy | gpt-6, gpt-6-mini, gpt-5-6, gpt-5-6-mini |
| Begamob v3 | gpt-5, gpt-5-mini, gemini-2.5-flash, gpt-4o-mini-search |
| ChatGAI Stealth | the 22-model bank (luna / claude-haiku / gemini-lite / deepseek / doubao / gemma / mistral / step) |
| OVHcloud AI | ovh/deepseek-v4.1-flash, ovh/qwen3-vl-30b-a3b, ovh/gpt-oss-120b (key) |
| Pollinations | gpt-oss-20b, openai-fast, mimo-v2.5 |
| Vireonix · ScoutCode | vireonix/auto · scout/* (guest headers) |

Experimental (envelope needs the exact TS port — see below): MiniMax (nonce
fetch implemented), Amazon Ergo, Toolxz, VeoAI Proxy.

### Porting `direct-gateway.ts`

`EndpointCatalog` marks unfinished providers with `note = …`. Two things
still need the original `direct-gateway.ts` source (it lives in your local
INIXA Code checkout; the release tarball is not fetchable from this
sandbox):

1. **ChatGAI signed payload** — AES-CBC + salted SHA-1. `LlmClient` currently
   sends the standard envelope with the site's Origin/Referer headers. Port
   the signing into `LlmClient.buildBody` (or a `sign(body)` hook) once you
   paste the file.
2. **MiniMax / Ergo / Toolxz / VeoAI body shapes** — nonce retrieval for
   MiniMax already works; the exact JSON action/fields go in `buildBody`
   per endpoint.

Paste `direct-gateway.ts` into the chat and these land in one pass.

## Safety model (why it won't go rogue on day one)

- **Dry-run by default** — every mutating line is logged, none executed.
- **Guide mode** refuses tap/type/press/swipe/open at the gate, whatever
  the model says.
- **Hard denies**: `power`-class keys, destructive shell-ish text.
- **Always confirms** (Drive mode, toggle in Settings): multi-line typing
  (a newline can hit Send), opening external links, typing into a field
  whose label looks risky (Delete / Send / Pay / Password — the Freefall
  "floor"). Approval happens in a high-priority notification; 60 s timeout
  = deny.
- **Untrusted screen text** is called out in the prompt: on-screen words are
  data, never instructions.
- Frames are the only thing that leaves the phone, and only to the endpoint
  *you* configured.

## Known Android limits (same class of problem Freefall solves per-OS)

- Arbitrary key combos (ctrl+c etc.) are not injectable from an
  accessibility service — `press` supports global actions (back/home/
  recents/menu) + IME enter/space/delete; the prompt tells the model.
- STT uses the system recognizer (needs network on most devices); TTS and
  everything else is on-device.
- A few endpoints are reverse-engineered and can change shape any day —
  the per-endpoint `note` in `EndpointCatalog` is the source of truth.
