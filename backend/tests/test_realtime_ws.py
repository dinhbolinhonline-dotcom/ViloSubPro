import pytest
from fastapi.testclient import TestClient
from app import main


def test_realtime_websocket_rejects_missing_token(monkeypatch):
    monkeypatch.setattr(main, "APP_TOKEN", "test-secret")
    monkeypatch.setattr(main, "OPENAI_API_KEY", "")
    client = TestClient(main.app)
    with pytest.raises(Exception):
        with client.websocket_connect(
            "/v1/realtime/translate?target_language=vi",
            headers={"Authorization": "Bearer wrong-token"},
        ):
            pass


def test_realtime_websocket_rejects_unconfigured_provider(monkeypatch):
    monkeypatch.setattr(main, "APP_TOKEN", "test-secret")
    monkeypatch.setattr(main, "OPENAI_API_KEY", "")
    client = TestClient(main.app)
    with pytest.raises(Exception):
        with client.websocket_connect(
            "/v1/realtime/translate?target_language=vi",
            headers={"Authorization": "Bearer test-secret"},
        ):
            pass

def test_realtime_language_normalization_and_allowlist():
    assert main.normalize_realtime_target_language("vi-VN") == "vi"
    assert main.normalize_realtime_target_language("zh-TW") == "zh"
    assert main.normalize_realtime_target_language("it-IT") == "it"
    assert main.normalize_realtime_target_language("ar") not in main.SUPPORTED_REALTIME_OUTPUTS
    assert main.normalize_realtime_target_language("th-TH") not in main.SUPPORTED_REALTIME_OUTPUTS


def test_realtime_websocket_successful_mock_relay(monkeypatch):
    """Exercise the complete authenticated proxy path without calling OpenAI."""
    import asyncio
    import json

    monkeypatch.setattr(main, "APP_TOKEN", "test-secret")
    monkeypatch.setattr(main, "OPENAI_API_KEY", "server-only-key")
    upstream_instances = []

    class FakeUpstream:
        def __init__(self):
            self.sent = []
            self.events = asyncio.Queue()
            self.events.put_nowait(json.dumps({"type": "session.created", "session": {"id": "mock"}}))
            upstream_instances.append(self)

        async def __aenter__(self):
            return self

        async def __aexit__(self, exc_type, exc, tb):
            return False

        async def send(self, raw):
            event = json.loads(raw)
            self.sent.append(event)
            if event.get("type") == "session.close":
                await self.events.put(json.dumps({"type": "session.closed"}))

        def __aiter__(self):
            return self

        async def __anext__(self):
            return await self.events.get()

    monkeypatch.setattr(main.websockets, "connect", lambda *args, **kwargs: FakeUpstream())
    client = TestClient(main.app)
    with client.websocket_connect(
        "/v1/realtime/translate?target_language=vi-VN",
        headers={"Authorization": "Bearer test-secret"},
    ) as websocket:
        created = websocket.receive_json()
        assert created["type"] == "session.created"
        websocket.send_json({"type": "session.input_audio_buffer.append", "audio": "AA=="})
        websocket.send_json({"type": "session.close"})
        closed = websocket.receive_json()
        assert closed["type"] == "session.closed"

    sent_types = [event["type"] for event in upstream_instances[0].sent]
    assert sent_types == ["session.update", "session.input_audio_buffer.append", "session.close"]
    session_update = upstream_instances[0].sent[0]
    assert session_update["session"]["audio"]["output"]["language"] == "vi"


def test_realtime_websocket_rejects_unsupported_language(monkeypatch):
    monkeypatch.setattr(main, "APP_TOKEN", "test-secret")
    monkeypatch.setattr(main, "OPENAI_API_KEY", "server-only-key")
    client = TestClient(main.app)
    with pytest.raises(Exception):
        with client.websocket_connect(
            "/v1/realtime/translate?target_language=ar",
            headers={"Authorization": "Bearer test-secret"},
        ):
            pass


def test_realtime_websocket_rejects_unsupported_client_event(monkeypatch):
    import asyncio
    import json

    monkeypatch.setattr(main, "APP_TOKEN", "test-secret")
    monkeypatch.setattr(main, "OPENAI_API_KEY", "server-only-key")

    class FakeUpstream:
        def __init__(self):
            self.events = asyncio.Queue()
            self.events.put_nowait(json.dumps({"type": "session.created"}))
        async def __aenter__(self): return self
        async def __aexit__(self, exc_type, exc, tb): return False
        async def send(self, raw): pass
        def __aiter__(self): return self
        async def __anext__(self): return await self.events.get()

    monkeypatch.setattr(main.websockets, "connect", lambda *args, **kwargs: FakeUpstream())
    client = TestClient(main.app)
    with client.websocket_connect(
        "/v1/realtime/translate?target_language=vi",
        headers={"Authorization": "Bearer test-secret"},
    ) as websocket:
        assert websocket.receive_json()["type"] == "session.created"
        websocket.send_json({"type": "session.update", "session": {}})
        with pytest.raises(Exception):
            websocket.receive_json()
