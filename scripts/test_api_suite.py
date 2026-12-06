#!/usr/bin/env python3
"""
End-to-end LAN API smoke test for android-edge-llm-server (Python 3 stdlib only).
Exercises health, OpenAI, Ollama, PII Anonymizer, Voice TTS, ML Kit OCR, Embeddings, and Reranker.
"""

import argparse
import base64
import json
import struct
import sys
import urllib.error
import urllib.request
import zlib


def make_minimal_png(width: int = 32, height: int = 32) -> bytes:
    """Builds a valid RGBA PNG purely with stdlib zlib/struct (used when no --image is provided)."""
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack("!I", len(data)) + tag + data + struct.pack("!I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = b"".join(b"\x00" + (b"\xff\xff\xff\xff" * width) for _ in range(height))
    ihdr = struct.pack("!IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


def http_req(url: str, method: str = "GET", payload=None, headers: dict = None, timeout: int = 60):
    hdrs = dict(headers or {})
    data = None
    if isinstance(payload, (dict, list)):
        data = json.dumps(payload).encode("utf-8")
        hdrs.setdefault("Content-Type", "application/json")
    elif isinstance(payload, (bytes, bytearray)):
        data = bytes(payload)
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, dict(resp.headers), resp.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def main() -> int:
    parser = argparse.ArgumentParser(description="Smoke-test all android-edge-llm-server HTTP APIs over LAN.")
    parser.add_argument("base_url", help="Base URL of the phone server, e.g. http://192.168.1.50:8080")
    parser.add_argument("--api-key", default="", help="Optional Bearer API key for /v1/* and /api/*")
    parser.add_argument("--pin", default="1357", help="LAN Admin PIN for /admin/status check (default: 1357)")
    parser.add_argument("--image", default="", help="Optional PNG/JPEG path for /v1/ocr")
    args = parser.parse_args()

    base = args.base_url.rstrip("/")
    api_hdrs = {"Authorization": f"Bearer {args.api_key}"} if args.api_key else {}
    pin_hdrs = {"X-Admin-Pin": args.pin}
    results = []

    def record(name: str, status: str, detail: str):
        results.append((name, status, detail))
        print(f"[{status:4}] {name:28} | {detail}")

    # 1. Health & Version
    st, _, body = http_req(f"{base}/health")
    health = json.loads(body) if st == 200 else {}
    record("GET /health", "PASS" if st == 200 else "FAIL", f"HTTP {st}, model_loaded={health.get('model_loaded')}")

    st, _, body = http_req(f"{base}/api/version")
    record("GET /api/version", "PASS" if st == 200 else "FAIL", f"HTTP {st} {body.decode('utf-8', 'ignore').strip()}")

    st, _, body = http_req(f"{base}/v1/models", headers=api_hdrs)
    record("GET /v1/models", "PASS" if st == 200 else "FAIL", f"HTTP {st}")

    # 2. Admin status (discover loaded sub-engines)
    st, _, body = http_req(f"{base}/admin/status", headers=pin_hdrs)
    admin = json.loads(body) if st == 200 else {}
    record("GET /admin/status", "PASS" if st == 200 else "FAIL", f"HTTP {st}, app={admin.get('app_version', '?')}")

    # 3. PII Anonymizer + Deanonymizer
    st, _, body = http_req(
        f"{base}/v1/anonymize",
        method="POST",
        headers=api_hdrs,
        payload={"text": "Mario Rossi CF RSSMRA85M01H501Z email mario@test.it", "use_ner": True},
    )
    anon = json.loads(body) if st == 200 else {}
    ok_anon = st == 200 and "<CF_" in anon.get("anonymized_text", "")
    record("POST /v1/anonymize", "PASS" if ok_anon else "FAIL", f"HTTP {st}, entities={len(anon.get('entities', []))}")
    if ok_anon:
        st2, _, body2 = http_req(
            f"{base}/v1/deanonymize",
            method="POST",
            headers=api_hdrs,
            payload={"text": anon["anonymized_text"], "mapping": anon["mapping"]},
        )
        restored = json.loads(body2).get("text", "") if st2 == 200 else ""
        record("POST /v1/deanonymize", "PASS" if "RSSMRA85M01H501Z" in restored else "FAIL", f"HTTP {st2}")

    # 4. Voice TTS
    st, _, body = http_req(f"{base}/v1/audio/voices", headers=api_hdrs)
    voices = json.loads(body).get("voices", []) if st == 200 else []
    record("GET /v1/audio/voices", "PASS" if st == 200 else "FAIL", f"HTTP {st}, count={len(voices)}")

    st, _, body = http_req(
        f"{base}/v1/audio/speech",
        method="POST",
        headers=api_hdrs,
        payload={"input": "Test audio edge server.", "language": "it-IT", "response_format": "wav"},
    )
    valid_wav = st == 200 and len(body) >= 44 and body[:4] == b"RIFF" and body[8:12] == b"WAVE"
    record("POST /v1/audio/speech", "PASS" if valid_wav else "FAIL", f"HTTP {st}, bytes={len(body)}")

    # 5. OCR
    if args.image:
        with open(args.image, "rb") as f:
            img_bytes = f.read()
    else:
        img_bytes = make_minimal_png()
    b64_payload = base64.b64encode(img_bytes).decode("ascii")
    st, _, body = http_req(
        f"{base}/v1/ocr",
        method="POST",
        headers=api_hdrs,
        payload={"image_base64": b64_payload},
    )
    ocr_res = json.loads(body) if st == 200 else {}
    record("POST /v1/ocr", "PASS" if st == 200 else "FAIL", f"HTTP {st}, engine={ocr_res.get('engine')}, ms={ocr_res.get('elapsed_ms')}")

    # 6. Embeddings (SKIP if unloaded)
    edge = admin.get("edge", {})
    if edge.get("embedding_loaded", True):
        st, _, body = http_req(
            f"{base}/v1/embeddings",
            method="POST",
            headers=api_hdrs,
            payload={"input": ["fattura elettronica", "partita iva"]},
        )
        record("POST /v1/embeddings", "PASS" if st == 200 else "FAIL", f"HTTP {st}")
        st2, _, _ = http_req(
            f"{base}/api/embed",
            method="POST",
            headers=api_hdrs,
            payload={"model": "onnx", "input": ["test ollama"]},
        )
        record("POST /api/embed", "PASS" if st2 == 200 else "FAIL", f"HTTP {st2}")
    else:
        record("POST /v1/embeddings", "SKIP", "No ONNX embedding model loaded")
        record("POST /api/embed", "SKIP", "No ONNX embedding model loaded")

    # 7. Reranker (SKIP if unloaded)
    if edge.get("reranker_loaded", False):
        st, _, _ = http_req(
            f"{base}/v1/rerank",
            method="POST",
            headers=api_hdrs,
            payload={"query": "F24", "documents": ["Il gatto dorme", "Scadenza F24"]},
        )
        record("POST /v1/rerank", "PASS" if st == 200 else "FAIL", f"HTTP {st}")
    else:
        record("POST /v1/rerank", "SKIP", "No ONNX reranker model loaded")

    # 8. LLM OpenAI & Ollama (SKIP if unloaded)
    if health.get("model_loaded"):
        st, _, _ = http_req(
            f"{base}/v1/chat/completions",
            method="POST",
            headers=api_hdrs,
            payload={"model": "active", "messages": [{"role": "user", "content": "Say OK"}], "max_tokens": 16, "stream": False},
        )
        record("POST /v1/chat/completions", "PASS" if st == 200 else "FAIL", f"HTTP {st}")
        st2, _, _ = http_req(
            f"{base}/api/chat",
            method="POST",
            headers=api_hdrs,
            payload={"model": "active", "messages": [{"role": "user", "content": "Say OK"}], "stream": False},
        )
        record("POST /api/chat", "PASS" if st2 == 200 else "FAIL", f"HTTP {st2}")
    else:
        record("POST /v1/chat/completions", "SKIP", "No LLM loaded")
        record("POST /api/chat", "SKIP", "No LLM loaded")

    fails = sum(1 for _, s, _ in results if s == "FAIL")
    passes = sum(1 for _, s, _ in results if s == "PASS")
    skips = sum(1 for _, s, _ in results if s == "SKIP")
    print(f"\nSummary: {passes} PASS, {skips} SKIP, {fails} FAIL")
    return 1 if fails > 0 else 0


if __name__ == "__main__":
    sys.exit(main())
