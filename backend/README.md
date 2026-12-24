# ViloSub Pro backend — P7

FastAPI service matching the Android API contract. Optional OpenAI adapters are enabled
automatically only when `OPENAI_API_KEY` is set on the server.

## Run locally
```bash
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
export VILOSUB_API_TOKEN='a-long-random-secret'
export OPENAI_API_KEY='your-server-side-api-key'
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

## API
- `GET /health`: provider readiness flags.
- `POST /v1/stt/transcribe`: authenticated multipart WAV upload. Uses `gpt-transcribe`.
- `POST /v1/translation/translate`: authenticated JSON translation using the Responses API.

`OPENAI_TRANSLATION_MODEL` is configurable; default is `gpt-6.3-astra`. Use a model enabled
for your API project. OpenAI API billing is separate from ChatGPT plans.

## Security
- Keep `OPENAI_API_KEY` only on the backend.
- Android sends only the backend bearer token.
- Use HTTPS, rate limiting, per-user authorization, quotas, and a clear consent/retention policy.
- This starter does not persist audio; it forwards bounded WAV bytes in memory.

## Tests
```bash
pytest -q
```
Tests mock provider HTTP calls; they do not require a live API key or incur API charges.

## Realtime WebSocket bridge (P9)
Android connects to:
`wss://YOUR_BACKEND/v1/realtime/translate?target_language=vi-VN`
with `Authorization: Bearer VILOSUB_API_TOKEN`.

The backend proxies to:
`wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate`
using the server-only `OPENAI_API_KEY`.

The proxy configures `session.audio.output.language` and optional input transcript model
`gpt-realtime-whisper`. Android streams base64 24 kHz PCM16 mono events:
`session.input_audio_buffer.append`. On stop it sends `session.close` and drains output until
`session.closed` or timeout. Do not close the upstream socket immediately after `session.close`.
