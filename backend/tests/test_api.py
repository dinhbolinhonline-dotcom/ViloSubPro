import os
import importlib
from fastapi.testclient import TestClient

os.environ["VILOSUB_API_TOKEN"] = "test-secret"
from app import main
client = TestClient(main.app)


def test_health_reports_unconfigured_providers():
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["stt_configured"] is False
    assert response.json()["translation_configured"] is False


def test_translation_requires_auth():
    response = client.post("/v1/translation/translate", json={
        "text": "hello", "source_language": "en", "target_language": "vi-VN"
    })
    assert response.status_code == 401


def test_translation_does_not_fake_success_when_provider_missing():
    response = client.post(
        "/v1/translation/translate",
        headers={"Authorization": "Bearer test-secret"},
        json={"text": "hello", "source_language": "en", "target_language": "vi-VN"},
    )
    assert response.status_code == 503
