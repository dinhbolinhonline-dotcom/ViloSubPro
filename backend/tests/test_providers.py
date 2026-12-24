import os
import pytest
import httpx

os.environ["VILOSUB_API_TOKEN"] = "test-secret"
os.environ["OPENAI_API_KEY"] = "test-openai-key"

from app import main


@pytest.mark.asyncio
async def test_openai_stt_adapter(monkeypatch):
    async def fake_post(self, url, **kwargs):
        assert url.endswith("/audio/transcriptions")
        assert kwargs["data"]["model"] == "gpt-transcribe"
        return httpx.Response(
            200, json={"text": "Hello world"},
            request=httpx.Request("POST", url)
        )
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    result = await main.OpenAISttProvider().transcribe(b"fake-wav", "en-US")
    assert result["text"] == "Hello world"
    assert result["language"] == "en"


@pytest.mark.asyncio
async def test_openai_translation_adapter(monkeypatch):
    async def fake_post(self, url, **kwargs):
        assert url.endswith("/responses")
        assert kwargs["json"]["store"] is False
        return httpx.Response(
            200,
            json={"output": [
                {"type": "reasoning", "summary": []},
                {"type": "message", "content": [
                    {"type": "output_text", "text": "Xin chào"}
                ]}
            ]},
            request=httpx.Request("POST", url)
        )
    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    result = await main.OpenAITranslationProvider().translate("Hello", "en", "vi-VN")
    assert result == "Xin chào"
