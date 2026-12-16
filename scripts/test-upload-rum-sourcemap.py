#!/usr/bin/env python3
"""Unit tests for scripts/upload-rum-sourcemap.py using a local mock OpenAPI server."""

from __future__ import annotations

from email.parser import BytesParser
from email.policy import default as email_default_policy
from http.server import BaseHTTPRequestHandler, HTTPServer
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import threading
import unittest
import zipfile


SCRIPT_PATH = Path(__file__).resolve().parent / "upload-rum-sourcemap.py"
SPEC = importlib.util.spec_from_file_location("upload_rum_sourcemap", SCRIPT_PATH)
assert SPEC and SPEC.loader
uploader = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(uploader)


def parse_multipart(content_type: str, body: bytes) -> tuple[dict[str, str], dict[str, bytes]]:
    raw = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("utf-8") + body
    msg = BytesParser(policy=email_default_policy).parsebytes(raw)
    fields: dict[str, str] = {}
    files: dict[str, bytes] = {}
    for part in msg.iter_parts():
        name = part.get_param("name", header="content-disposition")
        filename = part.get_param("filename", header="content-disposition")
        payload = part.get_payload(decode=True) or b""
        if filename:
            files[name] = payload
        else:
            fields[name] = payload.decode("utf-8")
    return fields, files


class MockOpenAPIState:
    def __init__(self) -> None:
        self.expected_api_key = "test-openapi-key-123"
        self.init_payloads: list[dict] = []
        self.parts: list[tuple[str, str, bytes]] = []
        self.merged: list[str] = []
        self.cancelled: list[str] = []
        self.return_empty_upload_id = False
        self.fail_on_chunk_index: int | None = None


class MockOpenAPIServer:
    def __init__(self, state: MockOpenAPIState) -> None:
        self.state = state

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format: str, *args: object) -> None:  # noqa: A002
                return

            def _send_json(self, status: int, payload: dict) -> None:
                encoded = json.dumps(payload).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(encoded)))
                self.end_headers()
                self.wfile.write(encoded)

            def do_POST(self) -> None:  # noqa: N802
                if self.headers.get("DF-API-KEY") != state.expected_api_key:
                    self._send_json(401, {"success": False, "message": "invalid api key"})
                    return

                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length)

                if self.path == "/api/v1/rum_sourcemap/multipart_upload_init":
                    payload = json.loads(body.decode("utf-8"))
                    state.init_payloads.append(payload)
                    if state.return_empty_upload_id:
                        self._send_json(
                            200,
                            {
                                "success": True,
                                "content": {"uploadId": "", "existsSameFile": True},
                            },
                        )
                    else:
                        self._send_json(
                            200,
                            {
                                "success": True,
                                "content": {"uploadId": "upload-001", "existsSameFile": False},
                            },
                        )
                    return

                if self.path == "/api/v1/rum_sourcemap/upload_part":
                    fields, files = parse_multipart(self.headers.get("Content-Type", ""), body)
                    chunk_index = int(fields["chunkIndex"])
                    if state.fail_on_chunk_index == chunk_index:
                        self._send_json(500, {"success": False, "message": "injected chunk error"})
                        return
                    state.parts.append((fields["uploadId"], fields["chunkIndex"], files["files"]))
                    self._send_json(200, {"success": True, "content": {}})
                    return

                if self.path == "/api/v1/rum_sourcemap/part_merge":
                    payload = json.loads(body.decode("utf-8"))
                    state.merged.append(payload["uploadId"])
                    self._send_json(200, {"success": True, "content": {}})
                    return

                if self.path == "/api/v1/rum_sourcemap/upload_cancel":
                    payload = json.loads(body.decode("utf-8"))
                    state.cancelled.append(payload["uploadId"])
                    self._send_json(200, {"success": True, "content": {}})
                    return

                self._send_json(404, {"success": False, "message": "not found"})

        self._server = HTTPServer(("127.0.0.1", 0), Handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    @property
    def endpoint(self) -> str:
        host, port = self._server.server_address
        return f"http://{host}:{port}"

    def __enter__(self) -> "MockOpenAPIServer":
        self._thread.start()
        return self

    def __exit__(self, exc_type: object, exc: object, tb: object) -> None:
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=5)


class UploadRumSourcemapTests(unittest.TestCase):
    def _create_zip(self, tmp_dir: Path, payload_size: int = 2500) -> Path:
        zip_path = tmp_dir / "demo-sourcemap-2.4.11.zip"
        with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_STORED) as zf:
            zf.writestr("assets/app.min.js.map", "A" * payload_size)
        return zip_path

    def test_multipart_upload_reconstructs_exact_archive(self) -> None:
        state = MockOpenAPIState()
        with tempfile.TemporaryDirectory() as tmp_str, MockOpenAPIServer(state) as server:
            zip_path = self._create_zip(Path(tmp_str), payload_size=2600)
            parser = uploader.build_parser()
            args = parser.parse_args(
                [
                    "--endpoint",
                    server.endpoint,
                    "--api-key",
                    state.expected_api_key,
                    "--app-id",
                    "observability_demo",
                    "--env",
                    "demo",
                    "--version",
                    "2.4.11",
                    "--need-cover",
                    "true",
                    "--file",
                    str(zip_path),
                ]
            )
            rc = uploader.upload_sourcemap(args, chunk_size_bytes=1024)
            self.assertEqual(rc, 0)
            self.assertEqual(
                state.init_payloads,
                [
                    {
                        "appId": "observability_demo",
                        "needCover": True,
                        "version": "2.4.11",
                        "env": "demo",
                    }
                ],
            )
            self.assertGreaterEqual(len(state.parts), 3)
            self.assertEqual([part[1] for part in state.parts], [str(i) for i in range(len(state.parts))])
            reassembled = b"".join(part[2] for part in state.parts)
            self.assertEqual(reassembled, zip_path.read_bytes())
            self.assertEqual(state.merged, ["upload-001"])
            self.assertEqual(state.cancelled, [])

    def test_upload_cancels_when_part_fails(self) -> None:
        state = MockOpenAPIState()
        state.fail_on_chunk_index = 1
        with tempfile.TemporaryDirectory() as tmp_str, MockOpenAPIServer(state) as server:
            zip_path = self._create_zip(Path(tmp_str), payload_size=2600)
            parser = uploader.build_parser()
            args = parser.parse_args(
                [
                    "--endpoint",
                    server.endpoint,
                    "--api-key",
                    state.expected_api_key,
                    "--app-id",
                    "observability_demo",
                    "--env",
                    "demo",
                    "--version",
                    "2.4.11",
                    "--need-cover",
                    "true",
                    "--file",
                    str(zip_path),
                ]
            )
            rc = uploader.upload_sourcemap(args, chunk_size_bytes=1024)
            self.assertEqual(rc, 1)
            self.assertEqual(state.merged, [])
            self.assertEqual(state.cancelled, ["upload-001"])

    def test_empty_upload_id_fails_without_calling_cancel(self) -> None:
        state = MockOpenAPIState()
        state.return_empty_upload_id = True
        with tempfile.TemporaryDirectory() as tmp_str, MockOpenAPIServer(state) as server:
            zip_path = self._create_zip(Path(tmp_str), payload_size=500)
            parser = uploader.build_parser()
            args = parser.parse_args(
                [
                    "--endpoint",
                    server.endpoint,
                    "--api-key",
                    state.expected_api_key,
                    "--app-id",
                    "observability_demo",
                    "--env",
                    "demo",
                    "--version",
                    "2.4.11",
                    "--need-cover",
                    "false",
                    "--file",
                    str(zip_path),
                ]
            )
            rc = uploader.upload_sourcemap(args, chunk_size_bytes=1024)
            self.assertEqual(rc, 1)
            self.assertEqual(state.parts, [])
            self.assertEqual(state.merged, [])
            self.assertEqual(state.cancelled, [])

    def test_rejects_endpoint_with_query_token(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_str:
            zip_path = self._create_zip(Path(tmp_str), payload_size=500)
            parser = uploader.build_parser()
            args = parser.parse_args(
                [
                    "--endpoint",
                    "https://openapi.guance.com?foo=bar",
                    "--api-key",
                    "dummy-key",
                    "--app-id",
                    "observability_demo",
                    "--file",
                    str(zip_path),
                ]
            )
            self.assertEqual(uploader.upload_sourcemap(args), 1)


if __name__ == "__main__":
    unittest.main()
