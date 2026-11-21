#!/usr/bin/env python3
"""Offline access-control tests for the ephemeral Family Hub screen relay."""
from __future__ import annotations

from io import BytesIO
from pathlib import Path
import sys
import time
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "web"))
from screen_relay import Frame, ScreenRelay, FRAME_TTL, MAX_JPEG, PATH_PATTERN


class Handler:
    def __init__(self, method="GET", token=None, body=b"", mime="image/jpeg"):
        self.command = method
        self.headers = {"Content-Type": mime, "Content-Length": str(len(body))}
        if token:
            self.headers["Authorization"] = "Bearer " + token
        self.rfile = BytesIO(body)
        self.wfile = BytesIO()
        self.response_code = None
        self.response_headers = {}

    def send_response(self, code):
        self.response_code = code

    def send_header(self, key, value):
        self.response_headers[key.lower()] = value

    def end_headers(self):
        pass


def fake_relay():
    relay = ScreenRelay(Path(__file__).resolve().parents[1] / "web")
    identities = {"uploader": "member123", "viewer": "owner123", "other": "stranger"}
    relay.authenticated_uid = lambda token: identities[token]
    relay.allowed = lambda token, uid, family, member, role: (
        (role == "publisher" and uid == member) or
        (role == "viewer" and uid == "owner123")
    )
    return relay


class RelayTest(unittest.TestCase):
    FAMILY = "family123"
    MEMBER = "member123"
    JPEG = b"\xff\xd8" + b"\x99" * 120 + b"\xff\xd9"

    def test_strict_url_paths(self):
        self.assertIsNotNone(PATH_PATTERN.fullmatch("/api/screen/family123/member123"))
        self.assertIsNone(PATH_PATTERN.fullmatch("/api/screen/family123/member123/extra"))
        self.assertIsNone(PATH_PATTERN.fullmatch("/api/screen/../../secret"))
        self.assertLessEqual(MAX_JPEG, 160_000)
        self.assertEqual(FRAME_TTL, 5.0)

    def test_anonymous_requests_denied(self):
        relay = fake_relay()
        for method in ("GET", "HEAD", "POST", "DELETE"):
            with self.subTest(method=method):
                h = Handler(method=method)
                relay.handle(h, self.FAMILY, self.MEMBER, method)
                self.assertEqual(h.response_code, 401)

    def test_only_member_publishes_and_owner_views(self):
        relay = fake_relay()
        for token in ("viewer", "other"):
            h = Handler(method="POST", token=token, body=self.JPEG)
            relay.handle(h, self.FAMILY, self.MEMBER, "POST")
            self.assertEqual(h.response_code, 403)
        post = Handler(method="POST", token="uploader", body=self.JPEG)
        relay.handle(post, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(post.response_code, 204)
        blocked = Handler(method="GET", token="other")
        relay.handle(blocked, self.FAMILY, self.MEMBER, "GET")
        self.assertEqual(blocked.response_code, 403)
        owner = Handler(method="GET", token="viewer")
        relay.handle(owner, self.FAMILY, self.MEMBER, "GET")
        self.assertEqual(owner.response_code, 200)
        self.assertEqual(owner.wfile.getvalue(), self.JPEG)
        self.assertEqual(owner.response_headers["content-type"], "image/jpeg")
        self.assertIn("no-store", owner.response_headers["cache-control"])

    def test_bad_content_type_and_oversized_upload_rejected(self):
        relay = fake_relay()
        h = Handler(method="POST", token="uploader", body=self.JPEG, mime="text/plain")
        relay.handle(h, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(h.response_code, 415)
        too_large = Handler(method="POST", token="uploader",
                            body=b"\xff\xd8" + b"\x00" * MAX_JPEG + b"\xff\xd9")
        relay.handle(too_large, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(too_large.response_code, 413)
        corrupt = Handler(method="POST", token="uploader", body=b"\x00" * 140)
        relay.handle(corrupt, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(corrupt.response_code, 400)

    def test_frames_expire_and_stop_removes_them(self):
        relay = fake_relay()
        relay.frames[(self.FAMILY, self.MEMBER)] = Frame(
            self.JPEG, time.monotonic() - FRAME_TTL - 1
        )
        stale = Handler(method="GET", token="viewer")
        relay.handle(stale, self.FAMILY, self.MEMBER, "GET")
        self.assertEqual(stale.response_code, 204)
        post = Handler(method="POST", token="uploader", body=self.JPEG)
        relay.handle(post, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(post.response_code, 204)
        repeated = Handler(method="POST", token="uploader", body=self.JPEG)
        relay.handle(repeated, self.FAMILY, self.MEMBER, "POST")
        self.assertEqual(repeated.response_code, 429)
        stop = Handler(method="DELETE", token="uploader")
        relay.handle(stop, self.FAMILY, self.MEMBER, "DELETE")
        self.assertEqual(stop.response_code, 204)
        after = Handler(method="GET", token="viewer")
        relay.handle(after, self.FAMILY, self.MEMBER, "GET")
        self.assertEqual(after.response_code, 204)

    def test_authority_uses_actual_family_owner_and_self_member(self):
        relay = ScreenRelay(Path(__file__).resolve().parents[1] / "web")
        calls = []
        def doc(path, token):
            calls.append(path)
            if path.endswith("/members/member123"):
                return {"fields": {"uid": {"stringValue": "member123"}}}
            return {"fields": {"ownerUid": {"stringValue": "owner123"}}}
        relay.firestore_doc = doc
        self.assertTrue(relay.allowed("viewer-token", "owner123",
                                      self.FAMILY, self.MEMBER, "viewer"))
        self.assertFalse(relay.allowed("viewer-token-b", "stranger",
                                       self.FAMILY, self.MEMBER, "viewer"))
        self.assertTrue(relay.allowed("uploader-token", "member123",
                                      self.FAMILY, self.MEMBER, "publisher"))
        self.assertFalse(relay.allowed("another", "stranger",
                                       self.FAMILY, self.MEMBER, "publisher"))
        self.assertIn("families/family123", calls)
        self.assertIn("families/family123/members/member123", calls)


if __name__ == "__main__":
    unittest.main()
