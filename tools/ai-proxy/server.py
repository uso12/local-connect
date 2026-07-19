#!/usr/bin/env python3
"""Loopback-only Local Connect development AI gateway. Python 3 standard library only."""

import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
import uuid
from datetime import date
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = "127.0.0.1"
PORT = int(os.environ.get("PORT", "8787"))
MODEL = os.environ.get("OPENAI_PROFILE_MODEL", "gpt-5.6-luna")
MAX_REQUEST_BYTES = 16 * 1024
MAX_PROVIDER_BYTES = 128 * 1024
INSTALL_DAILY_LIMIT = 10
GLOBAL_DAILY_LIMIT = 30
ALLOWED_TONES = {"warm", "witty", "direct"}
ALLOWED_OUTPUT_LANGUAGES = {"en", "zh-Hans"}
ALLOWED_PROMPT_KEYS = {
    "together_we_could",
    "simple_pleasures",
    "green_flags",
    "two_truths",
    "best_trip",
    "teach_me",
    "dating_goal",
    "unusual_skill",
    "perfect_sunday",
}

PROFILE_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "bio": {"type": "string", "maxLength": 80},
        "interests": {"type": "string", "maxLength": 60},
        "work": {"type": "string", "maxLength": 48},
        "school": {"type": "string", "maxLength": 48},
        "hometown": {"type": "string", "maxLength": 32},
        "prompts": {
            "type": "array",
            "maxItems": 3,
            "items": {
                "type": "object",
                "additionalProperties": False,
                "properties": {
                    "key": {"type": "string", "enum": sorted(ALLOWED_PROMPT_KEYS)},
                    "answer": {"type": "string", "maxLength": 160},
                },
                "required": ["key", "answer"],
            },
        },
    },
    "required": ["bio", "interests", "work", "school", "hometown", "prompts"],
}

SYSTEM_PROMPT = """You draft concise dating/friendship profile suggestions from user-provided notes.
The input field output_language is authoritative for every user-facing generated string: use English
for en and Simplified Chinese for zh-Hans, even when the notes use another language. Preserve proper
names as supplied. Never invent age, employer, education, location, achievements, preferences, or
other facts. If a factual field is unsupported, return an empty string. Interests must be a short
comma-separated string. Produce up to three distinct prompts. Keep the selected tone without sexual,
hateful, manipulative, or unsafe content. Return only the requested structured result."""

_usage_lock = threading.Lock()
_usage = {}
_global_usage = {"day": "", "count": 0}


def consume_quota(install_id):
    today = date.today().isoformat()
    with _usage_lock:
        if _global_usage["day"] != today:
            _global_usage.update(day=today, count=0)
            _usage.clear()
        entry = _usage.get(install_id, {"day": today, "count": 0})
        if entry["day"] != today:
            entry = {"day": today, "count": 0}
        if entry["count"] >= INSTALL_DAILY_LIMIT or _global_usage["count"] >= GLOBAL_DAILY_LIMIT:
            return False
        entry["count"] += 1
        _global_usage["count"] += 1
        _usage[install_id] = entry
        return True


def validate_request(value):
    if not isinstance(value, dict) or set(value) != {"task", "notes", "tone", "output_language"}:
        raise ValueError("invalid request shape")
    if value["task"] != "profile_draft":
        raise ValueError("unsupported task")
    if not isinstance(value["notes"], str) or not value["notes"].strip() or len(value["notes"].strip()) > 1000:
        raise ValueError("invalid notes")
    if value["tone"] not in ALLOWED_TONES:
        raise ValueError("invalid tone")
    if value["output_language"] not in ALLOWED_OUTPUT_LANGUAGES:
        raise ValueError("invalid output language")
    return {
        "notes": value["notes"].strip(),
        "tone": value["tone"],
        "output_language": value["output_language"],
    }


def validate_draft(value):
    expected = {"bio", "interests", "work", "school", "hometown", "prompts"}
    if not isinstance(value, dict) or set(value) != expected:
        raise ValueError("invalid draft shape")
    limits = {"bio": 80, "interests": 60, "work": 48, "school": 48, "hometown": 32}
    for key, limit in limits.items():
        if not isinstance(value[key], str) or len(value[key].strip()) > limit:
            raise ValueError("invalid {}".format(key))
        value[key] = value[key].strip()
    if not isinstance(value["prompts"], list) or len(value["prompts"]) > 3:
        raise ValueError("invalid prompts")
    clean_prompts = []
    seen_prompt_keys = set()
    for prompt in value["prompts"]:
        if not isinstance(prompt, dict) or set(prompt) != {"key", "answer"}:
            raise ValueError("invalid prompt shape")
        if prompt["key"] not in ALLOWED_PROMPT_KEYS:
            raise ValueError("invalid prompt key")
        if prompt["key"] in seen_prompt_keys:
            raise ValueError("duplicate prompt key")
        if not isinstance(prompt["answer"], str) or not prompt["answer"].strip() or len(prompt["answer"].strip()) > 160:
            raise ValueError("invalid prompt answer")
        seen_prompt_keys.add(prompt["key"])
        clean_prompts.append({"key": prompt["key"], "answer": prompt["answer"].strip()})
    value["prompts"] = clean_prompts
    if not any(value[key] for key in limits) and not clean_prompts:
        raise ValueError("draft has no suggestions")
    return value


def extract_output_text(response):
    if not isinstance(response, dict) or response.get("status") == "incomplete":
        raise ValueError("incomplete provider response")
    for item in response.get("output", []):
        if item.get("type") != "message":
            continue
        for part in item.get("content", []):
            if part.get("type") == "refusal":
                raise ValueError("provider refusal")
            if part.get("type") == "output_text" and isinstance(part.get("text"), str):
                return part["text"]
    raise ValueError("missing provider output")


def call_openai(input_value, request_id):
    payload = {
        "model": MODEL,
        "store": False,
        "reasoning": {"effort": "none"},
        "max_output_tokens": 800,
        "input": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": json.dumps(input_value, ensure_ascii=False)},
        ],
        "text": {
            "verbosity": "low",
            "format": {
                "type": "json_schema",
                "name": "profile_draft",
                "strict": True,
                "schema": PROFILE_SCHEMA,
            },
        },
    }
    request = urllib.request.Request(
        "https://api.openai.com/v1/responses",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": "Bearer {}".format(os.environ["OPENAI_API_KEY"]),
            "Content-Type": "application/json",
            "X-Client-Request-Id": request_id,
        },
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        body = response.read(MAX_PROVIDER_BYTES + 1)
        if len(body) > MAX_PROVIDER_BYTES:
            raise ValueError("provider response too large")
    return validate_draft(json.loads(extract_output_text(json.loads(body.decode("utf-8")))))


class GatewayHandler(BaseHTTPRequestHandler):
    server_version = "LocalConnectAiGateway/1"

    def do_GET(self):
        if self.path == "/health":
            self.send_json(200, {"ok": True, "providerConfigured": bool(os.environ.get("OPENAI_API_KEY"))})
        else:
            self.send_json(404, {"error": "not_found"})

    def do_POST(self):
        started = time.monotonic()
        request_id = str(uuid.uuid4())
        status = 502
        try:
            if self.path != "/v1/profile-draft":
                status = 404
                self.send_json(status, {"error": "not_found"})
                return
            if not os.environ.get("OPENAI_API_KEY"):
                status = 503
                self.send_json(status, {"error": "provider_not_configured"})
                return
            client_day_id = self.headers.get("X-Local-Connect-Client-Day", "")
            if not re.fullmatch(r"[0-9a-fA-F-]{36}", client_day_id):
                status = 400
                self.send_json(status, {"error": "invalid_client"})
                return
            length = int(self.headers.get("Content-Length", "0"))
            if length < 1 or length > MAX_REQUEST_BYTES:
                status = 413
                self.send_json(status, {"error": "invalid_request"})
                return
            input_value = validate_request(json.loads(self.rfile.read(length).decode("utf-8")))
            if not consume_quota(client_day_id):
                status = 429
                self.send_json(status, {"error": "rate_limited"})
                return
            draft = call_openai(input_value, request_id)
            status = 200
            self.send_json(status, {
                "draft": draft,
                "processing": {"location": "cloud", "provider": "openai", "model": MODEL},
            })
        except (ValueError, json.JSONDecodeError):
            status = 400
            self.send_json(status, {"error": "invalid_request"})
        except (urllib.error.URLError, TimeoutError, KeyError):
            status = 502
            self.send_json(status, {"error": "provider_unavailable"})
        except Exception:
            status = 502
            self.send_json(status, {"error": "provider_unavailable"})
        finally:
            print("request={} task=profile_draft status={} latency_ms={}".format(
                request_id, status, round((time.monotonic() - started) * 1000)
            ))

    def send_json(self, status, value):
        body = json.dumps(value, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, _format, *_args):
        # Never emit headers or bodies; the explicit line above records only status and latency.
        return


def main():
    if PORT < 1 or PORT > 65535:
        raise ValueError("PORT must be 1..65535")
    server = ThreadingHTTPServer((HOST, PORT), GatewayHandler)
    print("Local Connect AI gateway listening on http://{}:{}".format(HOST, PORT))
    print("model={} provider_key={}".format(MODEL, "configured" if os.environ.get("OPENAI_API_KEY") else "missing"))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
