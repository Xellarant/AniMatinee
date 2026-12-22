"""Bounded, opt-in comparison of the normal public metadata POSTs.

Keep inherited proxies and CA verification. Never record response text, cookies,
request URLs with queries, or unsanitized transport exceptions.
"""

import hashlib
import json
from pathlib import Path
import re
import textwrap
import time
import urllib.error
import urllib.request


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "plugins/AniWave/src/main/kotlin/org/animatinee/aniwave"
ENDPOINTS = ("https://graphql.anilist.co", "https://aniwave.cx/api/anilist")
PREVIEW_BYTES = 8192


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def production_request():
    descriptions = (SOURCE / "AniWaveDescriptions.kt").read_text(encoding="utf-8")
    provider = (SOURCE / "AniWaveProvider.kt").read_text(encoding="utf-8")
    query = re.search(r'val QUERY = """(.*?)"""\.trimIndent\(\)', descriptions, re.S)
    agent = re.search(r'const val GUEST_USER_AGENT = "([^"]+)"', provider)
    if query is None or agent is None:
        raise ValueError("Production metadata request could not be located")
    query = textwrap.dedent(query.group(1).replace("${'$'}", "$")).strip()
    body = json.dumps({"query": query, "variables": {"id": 205896}}, separators=(",", ":")).encode()
    return body, agent.group(1)


def summarize(status, headers, body):
    preview = body[:PREVIEW_BYTES].decode("utf-8", errors="replace")
    lower = preview.lower()
    mime = headers.get("Content-Type", "").split(";", 1)[0].strip().lower()
    result = {
        "status": status,
        "content_type": mime if mime in {"application/json", "text/html", "text/plain"} else "other_or_absent",
        "header_names": sorted({name.lower() for name in headers.keys()}),
        "body_markers": [name for name, needle in (
            ("cloudflare", "cloudflare"), ("cloudfront", "cloudfront"),
            ("verification", "just a moment"), ("access_denied", "access denied"),
            ("robots_denied", "robots_denied"), ("openai", "openai"),
            ("domain_not_allowed", "domain not allowed"), ("proxy_error", "proxy error"),
            ("rate_limit", "too many requests"),
        ) if needle in lower],
        "preview_truncated": len(body) > PREVIEW_BYTES,
    }
    server = headers.get("Server", "").lower()
    result["server_kind"] = next((name for name in ("cloudflare", "cloudfront", "nginx", "envoy") if name in server), "other_or_absent")
    reason = headers.get("X-Mitmproxy-Blocked-Reason", "").upper()
    if reason in {"ROBOTS_DENIED", "BLOCK_LIST", "INTERNAL", "HTTPS-ONLY"}:
        result["managed_proxy_reason"] = reason
    retry = headers.get("Retry-After", "")
    if retry.isascii() and retry.isdecimal() and len(retry) <= 10:
        result["retry_after_seconds"] = int(retry)
    try:
        document = json.loads(preview)
    except (ValueError, TypeError):
        result["json"] = False
        return result
    result["json"] = True
    if isinstance(document, dict):
        result["graphql_errors"] = bool(document.get("errors"))
        data = document.get("data")
        media = data.get("Media") if isinstance(data, dict) else None
        if isinstance(media, dict):
            result["matching_media_id"] = type(media.get("id")) is int and media["id"] == 205896
            description = media.get("description")
            result["description_characters"] = len(description) if isinstance(description, str) else 0
    return result


def probe(url, body, agent):
    request = urllib.request.Request(url, data=body, headers={
        "User-Agent": agent, "Content-Type": "application/json; charset=utf-8",
    }, method="POST")
    try:
        response = urllib.request.build_opener(NoRedirect).open(request, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    except (OSError, urllib.error.URLError) as error:
        cause = error.reason if isinstance(error, urllib.error.URLError) else error
        return {"endpoint": url, "error_type": type(cause).__name__}
    with response:
        result = summarize(response.code, response.headers, response.read(PREVIEW_BYTES + 1))
    return {"endpoint": url, **result}


def main():
    body, agent = production_request()
    results = []
    for endpoint in ENDPOINTS:
        if results:
            time.sleep(2)
        results.append(probe(endpoint, body, agent))
    print(json.dumps({"request_sha256": hashlib.sha256(body).hexdigest(),
                      "user_agent": agent, "method": "POST", "results": results}, indent=2))


if __name__ == "__main__":
    main()
