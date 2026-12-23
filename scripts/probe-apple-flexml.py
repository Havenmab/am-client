#!/usr/bin/env python3
"""Probe Apple Music's public audio-analysis and flexml-analysis resources.

No token is stored in the repository: the developer JWT is scraped from the public
music.apple.com web bundle at runtime. The page's first JWT is the short-lived
AMPWebPlay player token (amp-api rejects it with 401); this script selects the
first token whose `iss` is not AMPWebPlay.

Usage:
    python3 scripts/probe-apple-flexml.py 1685653199
"""

from __future__ import annotations

import base64
import json
import re
import sys
import urllib.parse
import urllib.request

ORIGIN = "https://music.apple.com"
API = "https://amp-api.music.apple.com"
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
JWT = re.compile(r"eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}")
SCRIPT = re.compile(r"/assets/index[^/\"]*\.js")


def fetch(url: str, token: str | None = None) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "en-US"})
    if token:
        req.add_header("Authorization", "Bearer " + token)
        req.add_header("Origin", ORIGIN)
        req.add_header("Referer", ORIGIN + "/")
        req.add_header("Accept", "application/json")
        req.add_header("x-apple-renewal", "true")
    with urllib.request.urlopen(req, timeout=30) as response:
        return response.read()


def issuer(token: str) -> str | None:
    try:
        payload = token.split(".")[1]
        payload += "=" * (-len(payload) % 4)
        return json.loads(base64.urlsafe_b64decode(payload)).get("iss")
    except Exception:
        return None


def developer_token(storefront: str = "us") -> str:
    page = fetch(f"{ORIGIN}/{storefront}/browse").decode("utf-8", "replace")
    paths = SCRIPT.findall(page)
    for path in paths:
        js = fetch(ORIGIN + path).decode("utf-8", "replace")
        candidates = JWT.findall(js)
        for candidate in candidates:
            if issuer(candidate) != "AMPWebPlay":
                return candidate
    # The page occasionally inlines a developer token directly.
    for candidate in JWT.findall(page):
        if issuer(candidate) != "AMPWebPlay":
            return candidate
    raise SystemExit("no developer JWT found in music.apple.com bundle")


def get_json(path: str, token: str) -> dict:
    return json.loads(fetch(API + path, token))


def main() -> None:
    song = sys.argv[1] if len(sys.argv) > 1 else "1685653199"
    storefront = sys.argv[2] if len(sys.argv) > 2 else "us"
    token = developer_token(storefront)
    # The host model's full loudness curve is not returned by default; the official app model
    # exposes it through the extend query.
    audio = get_json(
        f"/v1/catalog/{storefront}/songs/{song}/audio-analysis?extend=loudnessCurve", token
    )
    flex = get_json(f"/v1/catalog/{storefront}/songs/{song}/flexml-analysis", token)

    print("audio-analysis fields:", sorted(audio["data"][0]["attributes"]))
    beats = audio["data"][0]["attributes"].get("beats", {})
    print("  beats/beatsInMilliseconds:", len(beats.get("beatsInMilliseconds", [])))
    print("  beats/barsInMilliseconds:", len(beats.get("barsInMilliseconds", [])))
    print("  bpm:", audio["data"][0]["attributes"].get("bpm"))
    curve = audio["data"][0]["attributes"].get("loudnessCurve", {}).get("value", [])
    print("  loudnessCurve samples:", len(curve), "first:", curve[:5])
    print("  vocalActivity intervals:", len(audio["data"][0]["attributes"].get("vocalActivity", [])))

    flex_resource = flex["data"][0]
    attrs = flex_resource["attributes"]
    print("flexml-analysis fields:", sorted(attrs))
    video = attrs.get("videoEvents", {})
    times = video.get("timeInSeconds", [])
    scores = video.get("score", [])
    scales = {0: 0, 1: 0, 2: 0, 3: 0}
    for time, score in zip(times, scores):
        if score < 200 or score >= 900 or (score // 100) % 2:
            continue
        scales[(score // 100 - 2) // 2] += 1
    print("  videoEvents:", len(times), "events; scales", scales)
    print("  first 8 times/scores:", list(zip(times, scores))[:8])


if __name__ == "__main__":
    main()
