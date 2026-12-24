import os
import wave
import io
import json
import secrets
import httpx
import asyncio
import websockets
from typing import Protocol

from fastapi import FastAPI, Depends, File, Form, Header, HTTPException, UploadFile, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, Field

APP_TOKEN = os.getenv("VILOSUB_API_TOKEN", "")
OPENAI_API_KEY = os.getenv("OPENAI_API_KEY", "")
OPENAI_STT_MODEL = os.getenv("OPENAI_STT_MODEL", "gpt-transcribe")
OPENAI_TRANSLATION_MODEL = os.getenv("OPENAI_TRANSLATION_MODEL", "gpt-6.3-astra")
OPENAI_BASE_URL = os.getenv("OPENAI_BASE_URL", "https://api.openai.com/v1").rstrip("/")
OPENAI_REALTIME_MODEL = os.getenv("OPENAI_REALTIME_MODEL", "gpt-realtime-translate")
OPENAI_REALTIME_URL = os.getenv(
    "OPENAI_REALTIME_URL",
    "wss://api.openai.com/v1/realtime/translations"
)
MAX_AUDIO_BYTES = int(os.getenv("MAX_AUDIO_BYTES", str(8 * 1024 * 1024)))
app = FastAPI(title="ViloSub Pro Backend", version="0.1.0")


def require_token(authorization: str | None = Header(default=None)):
    if not APP_TOKEN:
        raise HTTPException(status_code=503, detail="Backend auth token is not configured")
    expected = f"Bearer {APP_TOKEN}"
    if not authorization or not secrets.compare_digest(authorization, expected):
        raise HTTPException(status_code=401, detail="Invalid bearer token")


class TranslateRequest(BaseModel):
    text: str = Field(min_length=1, max_length=12000)
    source_language: str = Field(default="auto", max_length=32)
    target_language: str = Field(min_length=2, max_length=32)


class SttProvider(Protocol):
    async def transcribe(self, wav_bytes: bytes, source_language: str) -> dict: ...


class TranslationProvider(Protocol):
    async def translate(self, text: str, source_language: str, target_language: str) -> str: ...


# Deliberately unavailable until a real provider is configured.
# Do not return fabricated transcripts/translations.
stt_provider: SttProvider | None = None
translation_provider: TranslationProvider | None = None


class OpenAISttProvider:
    """Server-side OpenAI file transcription adapter. Audio is not persisted by this app."""
    async def transcribe(self, wav_bytes: bytes, source_language: str) -> dict:
        headers = {"Authorization": f"Bearer {OPENAI_API_KEY}"}
        data = {"model": OPENAI_STT_MODEL, "response_format": "json"}
        lang = source_language.split("-")[0].strip().lower()
        if lang and lang != "auto":
            data["language"] = lang
        timeout = httpx.Timeout(connect=10.0, read=60.0, write=30.0, pool=10.0)
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(
                f"{OPENAI_BASE_URL}/audio/transcriptions",
                headers=headers,
                data=data,
                files={"file": ("capture.wav", wav_bytes, "audio/wav")},
            )
            response.raise_for_status()
            payload = response.json()
        transcript = str(payload.get("text", "")).strip()
        if not transcript:
            raise RuntimeError("STT provider returned empty text")
        return {"text": transcript, "language": lang or source_language}


class OpenAITranslationProvider:
    """Translation via Responses API; model is configurable for account availability."""
    async def translate(self, text: str, source_language: str, target_language: str) -> str:
        request = {
            "model": OPENAI_TRANSLATION_MODEL,
            "store": False,
            "instructions": (
                "You are a professional real-time speech translator. Translate the user's "
                "utterance into the requested target language. Return only the translation, "
                "without commentary, quotes, language labels, or explanations. Preserve names, "
                "numbers, meaning, tone, and sentence intent. If the source is already in the "
                "target language, return it naturally without adding content."
            ),
            "input": (
                f"Source language: {source_language or 'auto-detected'}\\n"
                f"Target language: {target_language}\\n"
                f"Text to translate:\\n{text}"
            ),
        }
        headers = {
            "Authorization": f"Bearer {OPENAI_API_KEY}",
            "Content-Type": "application/json",
        }
        timeout = httpx.Timeout(connect=10.0, read=45.0, write=20.0, pool=10.0)
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(
                f"{OPENAI_BASE_URL}/responses", headers=headers, json=request
            )
            response.raise_for_status()
            payload = response.json()

        # Responses can contain reasoning/tool items before the assistant message.
        pieces = []
        for item in payload.get("output", []):
            if item.get("type") != "message":
                continue
            for content in item.get("content", []):
                if content.get("type") == "output_text" and content.get("text"):
                    pieces.append(content["text"])
        result = "\\n".join(pieces).strip()
        if not result:
            raise RuntimeError("Translation provider returned empty output")
        return result


if OPENAI_API_KEY:
    stt_provider = OpenAISttProvider()
    translation_provider = OpenAITranslationProvider()


@app.get("/health")
async def health():
    return {
        "status": "ok",
        "stt_configured": stt_provider is not None,
        "translation_configured": translation_provider is not None,
    }


@app.post("/v1/stt/transcribe", dependencies=[Depends(require_token)])
async def transcribe(
    file: UploadFile = File(...),
    source_language: str = Form(default="auto"),
):
    if stt_provider is None:
        raise HTTPException(status_code=503, detail="STT provider is not configured")
    payload = await file.read(MAX_AUDIO_BYTES + 1)
    if len(payload) > MAX_AUDIO_BYTES:
        raise HTTPException(status_code=413, detail="Audio file exceeds configured limit")
    if len(payload) < 44 or payload[:4] != b"RIFF" or payload[8:12] != b"WAVE":
        raise HTTPException(status_code=415, detail="Expected PCM WAV")
    try:
        with wave.open(io.BytesIO(payload), "rb") as wav:
            if wav.getnchannels() != 1 or wav.getsampwidth() != 2 or wav.getframerate() != 16000:
                raise HTTPException(status_code=415, detail="Expected 16 kHz mono PCM16 WAV")
    except wave.Error as exc:
        raise HTTPException(status_code=415, detail="Invalid WAV file") from exc
    try:
        result = await stt_provider.transcribe(payload, source_language)
        if not isinstance(result, dict) or not str(result.get("text", "")).strip():
            raise HTTPException(status_code=502, detail="STT provider returned an empty result")
        return {
            "text": str(result["text"]),
            "language": result.get("language", source_language),
            "start_ms": int(result.get("start_ms", 0)),
            "end_ms": int(result.get("end_ms", 0)),
        }
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"STT provider error: {type(exc).__name__}") from exc


@app.post("/v1/translation/translate", dependencies=[Depends(require_token)])
async def translate(request: TranslateRequest):
    if translation_provider is None:
        raise HTTPException(status_code=503, detail="Translation provider is not configured")
    try:
        translated = await translation_provider.translate(
            request.text, request.source_language, request.target_language
        )
        if not translated or not translated.strip():
            raise HTTPException(status_code=502, detail="Translation provider returned an empty result")
        return {"translated_text": translated.strip()}
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Translation provider error: {type(exc).__name__}") from exc




SUPPORTED_REALTIME_OUTPUTS = {
    "en", "es", "pt", "fr", "ja", "ru", "zh", "de",
    "ko", "hi", "id", "vi", "it",
}


def normalize_realtime_target_language(value: str) -> str:
    return (value or "").split("-", 1)[0].lower()


def _bearer_valid(authorization: str | None) -> bool:
    if not APP_TOKEN or not authorization:
        return False
    return secrets.compare_digest(authorization, f"Bearer {APP_TOKEN}")


@app.websocket("/v1/realtime/translate")
async def realtime_translate(websocket: WebSocket):
    """Authenticated websocket bridge; the OpenAI API key remains server-side."""
    if not _bearer_valid(websocket.headers.get("authorization")):
        await websocket.close(code=4401, reason="Unauthorized")
        return
    if not OPENAI_API_KEY:
        await websocket.close(code=1013, reason="Realtime provider is not configured")
        return

    target_language = websocket.query_params.get("target_language", "vi")
    if not target_language or len(target_language) > 16:
        await websocket.close(code=4400, reason="Invalid target language")
        return
    # Realtime translation expects a language code such as "vi", not a regional tag like "vi-VN".
    target_language = target_language.split("-", 1)[0].lower()
    if target_language not in SUPPORTED_REALTIME_OUTPUTS:
        await websocket.close(code=4400, reason="Realtime target language is not supported")
        return

    await websocket.accept()
    upstream_url = f"{OPENAI_REALTIME_URL}?model={OPENAI_REALTIME_MODEL}"
    headers = {"Authorization": f"Bearer {OPENAI_API_KEY}"}

    try:
        async with websockets.connect(
            upstream_url,
            additional_headers=headers,
            open_timeout=15,
            close_timeout=5,
            ping_interval=20,
            ping_timeout=20,
            max_size=2 * 1024 * 1024,
        ) as upstream:
            # Configure output language and optional source transcript at session start.
            await upstream.send(json.dumps({
                "type": "session.update",
                "session": {
                    "audio": {
                        "output": {"language": target_language},
                        "input": {
                            "transcription": {"model": "gpt-realtime-whisper"}
                        }
                    }
                }
            }))

            graceful_close_requested = False

            async def client_to_openai():
                nonlocal graceful_close_requested
                while True:
                    raw = await websocket.receive_text()
                    if len(raw) > 256_000:
                        await websocket.close(code=4400, reason="Audio event too large")
                        return
                    try:
                        event = json.loads(raw)
                    except json.JSONDecodeError:
                        await websocket.close(code=4400, reason="Invalid JSON event")
                        return
                    if not isinstance(event, dict):
                        await websocket.close(code=4400, reason="Invalid event shape")
                        return
                    event_type = event.get("type")
                    # This proxy intentionally allows only append and graceful close.
                    if event_type == "session.input_audio_buffer.append":
                        audio = event.get("audio", "")
                        if not isinstance(audio, str) or len(audio) > 128_000:
                            await websocket.close(code=4400, reason="Invalid audio payload")
                            return
                        await upstream.send(raw)
                    elif event_type == "session.close":
                        graceful_close_requested = True
                        await upstream.send(raw)
                        return
                    else:
                        await websocket.close(code=4400, reason="Unsupported client event")
                        return

            async def openai_to_client():
                async for raw in upstream:
                    await websocket.send_text(raw)
                    try:
                        event = json.loads(raw)
                    except Exception:
                        continue
                    if event.get("type") == "session.closed":
                        return

            client_task = asyncio.create_task(client_to_openai())
            server_task = asyncio.create_task(openai_to_client())
            done, pending = await asyncio.wait(
                {client_task, server_task},
                return_when=asyncio.FIRST_COMPLETED,
            )

            # If the client requested session.close, keep the upstream listener alive
            # to forward trailing audio/transcript until session.closed.
            if client_task in done and not server_task.done():
                if graceful_close_requested:
                    try:
                        await asyncio.wait_for(server_task, timeout=15)
                    except asyncio.TimeoutError:
                        server_task.cancel()
                else:
                    # A dropped mobile connection should not keep an upstream session alive.
                    server_task.cancel()
            for task in pending:
                if not task.done():
                    task.cancel()
            for task in done:
                if not task.cancelled():
                    exc = task.exception()
                    if exc:
                        raise exc

    except WebSocketDisconnect:
        pass
    except Exception as exc:
        # Do not leak provider errors, credentials, or upstream response bodies.
        try:
            await websocket.close(code=1011, reason=f"Realtime bridge error: {type(exc).__name__}")
        except Exception:
            pass
