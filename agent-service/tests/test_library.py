import io

import pytest
from PIL import Image

from app.library import page_image, parse_file
from app.provider import DeepSeekProvider


def test_plain_text_handles_utf8_and_legacy_chinese_encodings():
    text = "并发实验"
    assert parse_file(text.encode("gb18030"), "text/plain")["pages"] == [text]
    assert parse_file(text.encode("utf-8-sig"), "text/plain")["pages"] == [text]
    with pytest.raises(ValueError):
        parse_file(b"\x00binary", "text/plain")


@pytest.mark.parametrize("kind,mime", [("PNG", "image/png"), ("PDF", "application/pdf")])
def test_renders_ocr_and_visual_attachment_without_exposing_raw_bytes(kind, mime, monkeypatch):
    sample = io.BytesIO()
    Image.new("RGB", (120, 40), "white").save(sample, format=kind)
    monkeypatch.setattr("app.library._ocr", lambda image: "Recovered evidence")
    parsed = parse_file(sample.getvalue(), mime)
    assert parsed["pages"] == ["Recovered evidence"]
    assert parsed["previewPdf"] is None
    assert page_image(sample.getvalue(), mime, 1).startswith("data:image/jpeg;base64,")


def test_flash_uses_multimodal_user_message_only_when_images_are_present():
    model = DeepSeekProvider("test")
    request = model._payload("system", "visible question", stream=True, images=("data:image/jpeg;base64,AA==",))
    assert request["messages"][1]["content"] == [
        {"type": "text", "text": "visible question"},
        {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,AA=="}},
    ]
    assert model._payload("system", "plain question", stream=True)["messages"][1]["content"] == "plain question"
