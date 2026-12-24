# ViloSub Pro — P14 Standalone Playback Foundation

## What P6 contains\n- Retains the P5 Android prototype and adds a separate FastAPI backend starter under `backend/`.\n- Removes `USAGE_UNKNOWN` from playback-capture matching; capture is limited to `USAGE_MEDIA` and `USAGE_GAME`.\n- Reworks the RMS segmenter to ignore leading silence, keep a short pre-roll, and bound memory. It remains a heuristic, not production VAD.\n\n## What P5 connects
- P2 AudioCaptureService now publishes PCM chunks through an in-process bounded-pipeline bridge.
- P3 pipeline receives PCM frames and performs silence segmentation.
- Cloud STT adapter converts PCM to WAV and calls the configurable ViloSub backend.
- Cloud translation adapter calls the backend translation endpoint.
- P4 translation presenter routes translated text to Android TTS and optional floating subtitle overlay.
- Main screen exposes target language, speech/overlay toggles, backend URL and session-only bearer token.
- MediaProjection foreground service now uses the explicit mediaProjection foreground service type on Android 10+.

## Backend contract (must be implemented separately)
Base URL must be HTTPS.

### POST /v1/stt/transcribe
Content-Type: multipart/form-data
Fields:
- `file`: WAV audio, 16 kHz mono PCM16
- `source_language`: language code or `auto`

Response:
```json
{"text":"Hello there","language":"en","start_ms":0,"end_ms":1200}
```

### POST /v1/translation/translate
Content-Type: application/json
```json
{"text":"Hello there","source_language":"en","target_language":"Tiếng Việt"}
```
Response:
```json
{"translated_text":"Xin chào"}
```

The backend must implement real STT and translation providers, authentication, rate limiting, consent handling and data retention controls. The app does not bundle vendor API keys.

## Critical limitations
- P5 is an integrated prototype, not a verified production app.
- Cloud backend does not exist by default; without a compatible HTTPS backend, translation will fail visibly.
- P3 silence segmentation is a basic heuristic and can cut speech incorrectly or fail to split some utterances. Tune/test VAD.
- Cloud STT calls currently use HTTP request/response per segment, not streaming WebSocket; latency may exceed realtime target.
- PCM frames are captured and passed in-process. This implementation has not been compiled or tested on a physical device.
- Playback capture is subject to Android source-app capture policy; protected apps and many calls cannot be captured.
- The overlay permission and background execution rules vary by Android version/manufacturer.
- Android TextToSpeech voice/language availability depends on installed speech engines and voice data.

## Privacy
- Audio is sent to the configured HTTPS backend only after the user enters a URL/token and starts capture.
- Token is kept in process memory only and is not persisted by this prototype.
- No raw audio file is saved by the app.
- User should use a backend they control and configure retention/deletion policy.

## Build
Open in Android Studio with JDK 17 and Gradle 8.9; run `assembleDebug`.
Check Gradle sync and fix any compile/device-specific issues before installing.
\n\n## P6 validation status\n- Source package only. No Android Gradle build or physical-device test has been run in this environment.\n- Backend starts only after installing its Python requirements and setting `VILOSUB_API_TOKEN`.\n- STT/translation providers are intentionally not configured; endpoints return HTTP 503 until real providers are integrated.\n- Do not expose the backend directly to the internet without TLS, rate limiting, monitoring, and a production identity/consent model.\n
## P7 changes
- Pipeline stop now drains queued PCM and flushes the final partial speech segment.
- Backend can activate OpenAI STT (`gpt-transcribe`) and translation (Responses API) when
  `OPENAI_API_KEY` is configured on the server.
- Translation model is configurable; default `gpt-6.3-astra`. Change it to a model enabled
  for your API project if needed.
- The Android app communicates only with your backend; the OpenAI key is never embedded in the APK.
- Responses requests set `store=false`; this starter does not persist audio.

## P7 setup
1. Copy `backend/.env.example` to `.env` on the server.
2. Set a long random `VILOSUB_API_TOKEN`.
3. Set `OPENAI_API_KEY` on the server; leave blank to keep providers disabled.
4. Confirm the selected translation model is enabled for your API project.
5. Deploy behind HTTPS and configure the backend URL + `VILOSUB_API_TOKEN` in Android.

## Important limitations
- P7 uses bounded file transcription requests, not a persistent low-latency Realtime WebSocket session.
- Translation latency depends on segment length, network and provider load.
- OpenAI API usage is billed separately from ChatGPT subscription plans.
- No API key was supplied or used; no live API call was made.
- No Android Gradle build or physical-device test has been performed.
- Playback capture remains conditional on the source app allowing Android playback capture.

## P8 — Build & CI
- Added a unified GitHub Actions workflow for backend tests and Android debug APK compilation.
- CI runs Python compile checks, backend tests, Android unit tests, and `assembleDebug`.
- Added a minimal Android build-contract test and pinned `pytest-asyncio` so async backend tests run in clean CI.
- The previous standalone Android workflow is retained as a manual entrypoint.

## P8 verification status
- Backend test suite is run locally before packaging.
- Android Gradle build is delegated to GitHub Actions because this workspace has no Android SDK or Gradle installation.
- A green CI run is required before calling the APK build verified. The source archive itself is not an APK.

## P9 — Realtime translation WebSocket
- Added authenticated backend WebSocket bridge: `/v1/realtime/translate?target_language=...`.
- The backend connects to OpenAI's dedicated `/v1/realtime/translations?model=gpt-realtime-translate` endpoint.
- OpenAI API key remains server-side; Android authenticates only with the ViloSub backend token.
- Android realtime client converts captured 16 kHz mono PCM16 into 24 kHz mono PCM16, batches 200 ms windows, and streams base64 audio append events.
- Receives translated transcript deltas and translated audio deltas; translated audio is played through Android `AudioTrack`.
- `Realtime` is enabled by default. Uncheck it to use the P7 file-based STT + translation fallback.
- The existing `session.close` flow waits for final events before force-closing after a bounded timeout.

## P9 limitations and verification
- Backend unit tests validate websocket authorization and disabled-provider rejection; they do not contact OpenAI.
- No live API key was supplied; no live upstream WebSocket session was created.
- Android Gradle build/device test remains pending GitHub Actions and a real device.
- The realtime API accepts 24 kHz PCM16 mono. Android capture still depends on source-app playback-capture policy.
- Realtime translation output is model-generated speech; when `Đọc` is off, audio playback is muted but captions remain active.

### P9 language support note (corrected in P10)
Realtime translation currently documents 13 target output languages: English, Spanish,
Portuguese, French, Japanese, Russian, Chinese, German, Korean, Hindi, Indonesian,
Vietnamese, and Italian. The UI selector was adjusted to this supported set. The file-based
fallback may support additional target languages depending on the translation backend and
installed Android TTS language data.


## P10 — Realtime lifecycle hardening
- Flushes a final partial PCM frame by zero-padding to a complete 200 ms frame before `session.close`; this prevents silently discarding the last syllable/word at stop.
- Separates the 15-second drain timeout from the audio playback executor. The timeout no longer blocks queued translated audio deltas.
- Preserves playback delta order and drains queued audio before releasing `AudioTrack` after `session.closed`.
- Cancels drain timers and shuts down executors on normal close, timeout, and WebSocket failure.
- Backend immediately cancels upstream work on an unexpected mobile disconnect, while preserving a bounded graceful drain after an explicit `session.close`. Invalid JSON/event shapes are rejected.
- Adds an end-to-end mock WebSocket relay test covering session configuration, PCM append forwarding, and graceful close without contacting OpenAI.
- Corrects the Android language selector to exactly the 13 documented realtime output languages; removes unsupported Thai/Arabic choices and includes Italian.

## P10 verification status
- Backend tests: 9/9 passed locally; Python compile check passed.
- No OpenAI live session was created. Android Gradle build and physical-device tests remain unverified; a green GitHub Actions run is still required.


## P11 reliability update

- Android realtime outbound writes now pass through a single-threaded, bounded queue (25 x 200 ms frames, approximately 5 seconds).
- PCM frames and `session.close` are serialized, preventing the close event from overtaking queued audio.
- Sustained network backpressure is surfaced as an explicit error and the session is closed instead of accumulating unbounded latency or silently growing memory use.
- Backend tests now cover unsupported target languages and unsupported client event types.

Validation in this package: backend tests and Python compilation are run at packaging time. Android Gradle build, live OpenAI connectivity, and physical-device capture remain unverified until CI/device testing.


## P12 — Android capture lifecycle hardening
- Replaced overlapping AudioRecord/MediaProjection cleanup paths with one idempotent shutdown routine.
- Explicit stop, MediaProjection revocation, capture-thread exit and service destruction now converge on the same cleanup guard.
- AudioRecord is stopped first to unblock `read()`, the reader thread is joined briefly, and only then are recorder/projection resources released.
- Removed dead RMS diagnostic code that could never report a negative RMS value.
- Updated the app build label and CI APK artifact name to P12.

P12 remains a source build. The service lifecycle change requires Android CI compilation and repeated physical-device start/stop testing; neither is claimed as passed here.


## P13 engineering update

P13 focuses on deterministic capture shutdown and final-audio delivery:

- `AudioRecord.release()` is deferred until the PCM reader thread has exited. A dedicated cleanup thread performs the join so the main thread is never blocked waiting for the reader.
- The capture bus emits a stop notification only after the reader has exited and all final PCM frames have been published. The Activity then drains/stops the translation pipeline and realtime session.
- Repeated start requests are rejected while a capture is active or permission flow is pending.
- Microphone permission success now resumes the capture permission flow; denial produces an explicit status.
- Activity shutdown uses `stopService()` rather than creating a new Service instance just to send a stop command.

The change is source-level verified and covered by a build-contract test. It still requires Android CI and device validation; no APK is claimed as built or tested in this environment.


## P14 — Integrated playback foundation

- Added AndroidX Media3 ExoPlayer and an in-app video player for user-selected local video files.
- Added direct media URL routing for common MP4, WebM, HLS, MP3 and M4A URLs.
- Added browser back, forward and reload controls while keeping website playback inside the embedded WebView.
- Enabled Android playback capture eligibility for media rendered by this app. Android capture policy, source audio usage, and device behavior still apply.
- CI now includes the isolated `vilosub-permission-check` branch and publishes the artifact as `ViloSubPro-standalone-debug`.
- App version is 0.14.0 (versionCode 14).

## P14 known gaps — not a final release

- Direct media URL playback requires a directly accessible media URL. DRM, signed/expiring URLs, cookies, and authenticated websites may require their own web player and may not be playable by ExoPlayer.
- The embedded WebView does not yet include persistent tabs, browser history/bookmarks/download manager, or a dedicated web file chooser.
- The translation backend is a separately deployed HTTPS service. This repository does not contain a hosted backend instance or production API credentials.
- A release-signed APK, automated end-to-end device tests, and physical-device validation remain outstanding.
- Do not treat this development artifact as a finished production release until all release checklist gates pass.
