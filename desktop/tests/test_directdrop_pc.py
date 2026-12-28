"""Comprehensive automated test suite for DirectDrop PC v2.1.1-v2."""

from __future__ import annotations

import http.client
import io
import json
import os
import re
import socket
import tempfile
import time
import unittest
import urllib.parse
import urllib.request
import zipfile

from directdrop_pc import crypto_e2e
from directdrop_pc.config import ConfigStore, QUICK_SAVE_ALL, QUICK_SAVE_OFF
from directdrop_pc.discovery import DiscoveryDaemon
from directdrop_pc.drive import LocalDriveManager
from directdrop_pc.http_server import DirectDropHttpServer
from directdrop_pc.qr import make_qr_matrix, make_qr_svg
from directdrop_pc.security import ClientAccessManager, hash_password, safe_join_inside, verify_password
from directdrop_pc.transfers import DirectTransferManager
from directdrop_pc.web_ui import get_web_asset


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def _post_json(url: str, obj: dict):
    req = urllib.request.Request(
        url,
        data=json.dumps(obj).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=5) as r:
        return r.status, json.loads(r.read().decode("utf-8"))


class TestDirectDropPC(unittest.TestCase):
    def test_e2e_crypto_wire_compat_and_backends(self):
        kp_a = crypto_e2e.generate_ephemeral_keypair()
        kp_b = crypto_e2e.generate_ephemeral_keypair()
        self.assertEqual(len(kp_a.public_spki_der()), 91)

        key_ab = crypto_e2e.derive_session_key(kp_a, kp_b.public_key_b64(), "offer-42")
        key_ba = crypto_e2e.derive_session_key(kp_b, kp_a.public_key_b64(), "offer-42")
        self.assertEqual(len(key_ab), 32)
        self.assertEqual(key_ab, key_ba)

        from cryptography.hazmat.primitives.asymmetric import ec
        from cryptography.hazmat.primitives import serialization
        pub_a = serialization.load_der_public_key(kp_a.public_spki_der())
        priv_b = ec.derive_private_key(kp_b.priv_scalar, ec.SECP256R1())
        shared_ref = priv_b.exchange(ec.ECDH(), pub_a)
        key_ref = crypto_e2e.hkdf_sha256(shared_ref, b"offer-42", crypto_e2e.HKDF_INFO, 32)
        self.assertEqual(key_ab, key_ref)

        payload = os.urandom(310 * 1024 + 17)
        ct_buf = io.BytesIO()
        sent = crypto_e2e.encrypt_stream(io.BytesIO(payload), ct_buf, key_ab, "offer-42", 0)
        self.assertEqual(sent, len(payload))
        self.assertTrue(ct_buf.getvalue().startswith(b"DDE1"))

        pt_buf = io.BytesIO()
        recvd = crypto_e2e.decrypt_stream(io.BytesIO(ct_buf.getvalue()), pt_buf, key_ba, "offer-42", 0)
        self.assertEqual(recvd, len(payload))
        self.assertEqual(pt_buf.getvalue(), payload)

        lib = crypto_e2e._load_libcrypto()
        if lib is not None:
            orig_flag = crypto_e2e._HAS_CRYPTOGRAPHY
            orig_lib = crypto_e2e._LIBCRYPTO
            try:
                crypto_e2e._HAS_CRYPTOGRAPHY = False
                crypto_e2e._LIBCRYPTO = lib
                pt2 = io.BytesIO()
                crypto_e2e.decrypt_stream(io.BytesIO(ct_buf.getvalue()), pt2, key_ba, "offer-42", 0)
                self.assertEqual(pt2.getvalue(), payload)
            finally:
                crypto_e2e._HAS_CRYPTOGRAPHY = orig_flag
                crypto_e2e._LIBCRYPTO = orig_lib

        tampered = bytearray(ct_buf.getvalue())
        tampered[40] ^= 0xFF
        with self.assertRaises(Exception):
            crypto_e2e.decrypt_stream(io.BytesIO(bytes(tampered)), io.BytesIO(), key_ba, "offer-42", 0)

    def test_security_and_qr(self):
        h = hash_password("s3cr3t!")
        self.assertTrue(verify_password(h, "s3cr3t!"))
        self.assertFalse(verify_password(h, "wrong"))

        with tempfile.TemporaryDirectory() as td:
            self.assertIsNone(safe_join_inside(td, ["..", "etc", "passwd"]))
            ok = safe_join_inside(td, ["sub", "file.txt"])
            self.assertIsNotNone(ok)

        mat = make_qr_matrix("http://192.168.1.42:8765")
        self.assertGreaterEqual(len(mat), 21)
        self.assertEqual(len(mat), len(mat[0]))
        svg = make_qr_svg("http://192.168.1.42:8765")
        self.assertTrue(svg.startswith("<svg") and svg.endswith("</svg>"))

    def test_web_ui_integrity_credits_zero_emojis(self):
        html = get_web_asset("index.html").decode("utf-8")
        manifest = json.loads(get_web_asset("manifest.webmanifest").decode("utf-8"))
        self.assertEqual(manifest["display"], "fullscreen")
        self.assertIn("requestFullscreen", html)
        self.assertIn("autoDetectDesktop", html)
        self.assertIn("Live on Wi-Fi", html)
        self.assertIn("manifest.webmanifest", html)

        # Verify ZERO emojis in Web UI
        emojis = re.findall(r"[\U0001F300-\U0001FAFF\u2600-\u27BF]", html)
        self.assertEqual(emojis, [], f"Found unexpected emojis: {emojis}")

        # Verify clean credits are present and Material 3 / Shields.io are removed
        for credit in (
            "mgxarnab",
            "@aosp_arnab",
            "Cyberkillert/SpotCast",
            "matan-h/Transfer",
            "localsend/localsend",
            "GPL-3.0",
        ):
            self.assertIn(credit, html, f"Missing credit: {credit}")
        for banned in ("m3.material.io", "shields.io", "Shields.io", "Material 3 Expressive"):
            self.assertNotIn(banned, html, f"Removed credit/bloat still present: {banned}")

        # Verify no duplicate static IDs in HTML
        m = re.search(r"<script>([\s\S]*?)</script>", html)
        self.assertIsNotNone(m)
        html_only = html[: m.start()]
        ids = re.findall(r'id="([^"]+)"', html_only)
        self.assertEqual(len(ids), len(set(ids)), "Duplicate static HTML id found")

    def test_full_host_control_api_pna_and_cross_connect(self):
        with tempfile.TemporaryDirectory() as td:
            share_dir = os.path.join(td, "shared")
            extra_dir = os.path.join(td, "extra")
            dl_a = os.path.join(td, "dl_a")
            dl_b = os.path.join(td, "dl_b")
            for d in (share_dir, extra_dir, dl_a, dl_b):
                os.makedirs(d)

            sample_file = os.path.join(share_dir, "demo.bin")
            sample_bytes = b"DirectDrop-Range-Test-" + os.urandom(40_000)
            with open(sample_file, "wb") as f:
                f.write(sample_bytes)

            port_a, port_b = _free_port(), _free_port()
            cfg_a = ConfigStore(os.path.join(td, "cfg_a.json"))
            cfg_a.port = port_a
            cfg_a.save_dir = dl_a
            cfg_a.device_alias = "Sender-PC"

            cfg_b = ConfigStore(os.path.join(td, "cfg_b.json"))
            cfg_b.port = port_b
            cfg_b.save_dir = dl_b
            cfg_b.device_alias = "Receiver-PC"
            cfg_b.quick_save_mode = QUICK_SAVE_OFF
            cfg_b.add_shared_folder(share_dir, "Media")

            drive_a = LocalDriveManager(cfg_a)
            acc_a = ClientAccessManager(False)
            tx_a = DirectTransferManager(cfg_a)
            disc_a = DiscoveryDaemon(cfg_a)
            srv_a = DirectDropHttpServer(cfg_a, drive_a, acc_a, tx_a, disc_a, port=port_a)

            drive_b = LocalDriveManager(cfg_b)
            acc_b = ClientAccessManager(False)
            tx_b = DirectTransferManager(cfg_b)
            disc_b = DiscoveryDaemon(cfg_b)
            srv_b = DirectDropHttpServer(cfg_b, drive_b, acc_b, tx_b, disc_b, port=port_b)

            srv_a.start()
            srv_b.start()
            try:
                base_a = f"http://127.0.0.1:{port_a}"
                base_b = f"http://127.0.0.1:{port_b}"

                # 1. Verify Private Network Access (PNA) header on OPTIONS preflight + GET /api/v1/info
                conn = http.client.HTTPConnection("127.0.0.1", port_b, timeout=5)
                conn.request("OPTIONS", "/api/v1/info", headers={"Origin": "https://mgxarnab.github.io"})
                opt_resp = conn.getresponse()
                opt_resp.read()
                self.assertEqual(opt_resp.status, 204)
                self.assertEqual(opt_resp.getheader("Access-Control-Allow-Private-Network"), "true")
                self.assertEqual(opt_resp.getheader("Access-Control-Allow-Origin"), "*")
                conn.close()

                # 2. Unified /api/v1/state & /api/v1/qr
                with urllib.request.urlopen(f"{base_b}/api/v1/state", timeout=5) as r:
                    st = json.loads(r.read().decode())
                    self.assertTrue(st["info"]["isHost"])
                    self.assertEqual(st["settings"]["deviceAlias"], "Receiver-PC")
                    self.assertEqual(len(st["roots"]), 1)

                with urllib.request.urlopen(f"{base_b}/api/v1/qr", timeout=5) as r:
                    self.assertIn("image/svg+xml", r.headers.get("Content-Type", ""))
                    self.assertIn(b"<svg", r.read())

                # 3. Host settings API + add/remove shared folders
                code, res = _post_json(f"{base_b}/api/v1/settings", {"deviceAlias": "Arnab-Linux", "quickSaveMode": QUICK_SAVE_ALL})
                self.assertEqual(code, 200)
                self.assertEqual(res["settings"]["deviceAlias"], "Arnab-Linux")

                code, res = _post_json(f"{base_b}/api/drive/roots/add", {"path": extra_dir, "name": "Extra"})
                self.assertEqual(code, 200)
                self.assertEqual(res["root"]["name"], "Extra")
                code, res = _post_json(f"{base_b}/api/drive/roots/remove", {"name": "Extra"})
                self.assertTrue(res["ok"])

                # 4. Browser-staged file send (/api/v1/send-stage -> /api/v1/send-local -> Receiver B)
                payload = os.urandom(280 * 1024 + 5)
                req = urllib.request.Request(
                    f"{base_a}/api/v1/send-stage?name=staged_test.bin",
                    data=payload,
                    method="POST",
                )
                with urllib.request.urlopen(req, timeout=10) as r:
                    staged = json.loads(r.read().decode())
                self.assertTrue(os.path.isfile(staged["path"]))

                code, sres = _post_json(f"{base_a}/api/v1/send-local", {
                    "peerBaseUrl": base_b,
                    "peerName": "Arnab-Linux",
                    "paths": [staged["path"]],
                    "cleanupPaths": [staged["path"]],
                })
                self.assertEqual(code, 200)
                tid = sres["transfer"]["id"]
                for _ in range(80):
                    with urllib.request.urlopen(f"{base_a}/api/v1/state", timeout=5) as r:
                        cur = next(t for t in json.loads(r.read().decode())["transfers"] if t["id"] == tid)
                    if cur["state"] in ("DONE", "FAILED", "CANCELED"):
                        break
                    time.sleep(0.05)
                self.assertEqual(cur["state"], "DONE", cur["message"])
                saved = os.path.join(dl_b, "staged_test.bin")
                self.assertTrue(os.path.isfile(saved))
                with open(saved, "rb") as f:
                    self.assertEqual(f.read(), payload)
                # Verify staged temp file was cleaned up!
                self.assertFalse(os.path.exists(staged["path"]))

                # 5. Manual incoming offer approval via /api/v1/offer/respond + Receive PIN retry via /api/v1/transfers/retry-pin
                _post_json(f"{base_b}/api/v1/settings", {"quickSaveMode": QUICK_SAVE_OFF, "receivePin": "9876"})
                code, tres = _post_json(f"{base_a}/api/v1/send-text", {
                    "peerBaseUrl": base_b,
                    "peerName": "Arnab-Linux",
                    "text": "hello from web ui",
                })
                self.assertEqual(code, 200)
                text_tid = tres["transfer"]["id"]
                for _ in range(40):
                    with urllib.request.urlopen(f"{base_a}/api/v1/state", timeout=5) as r:
                        cur_t = next(t for t in json.loads(r.read().decode())["transfers"] if t["id"] == text_tid)
                    if cur_t["pinRequired"]:
                        break
                    time.sleep(0.05)
                self.assertTrue(cur_t["pinRequired"])

                _post_json(f"{base_a}/api/v1/transfers/retry-pin", {"id": text_tid, "pin": "9876"})
                pending_id = None
                for _ in range(40):
                    with urllib.request.urlopen(f"{base_b}/api/v1/state", timeout=5) as r:
                        offers = json.loads(r.read().decode())["pendingOffers"]
                    if offers:
                        pending_id = offers[0]["id"]
                        break
                    time.sleep(0.05)
                self.assertIsNotNone(pending_id)
                _post_json(f"{base_b}/api/v1/offer/respond", {"id": pending_id, "accept": True})

                for _ in range(60):
                    with urllib.request.urlopen(f"{base_a}/api/v1/state", timeout=5) as r:
                        cur_t = next(t for t in json.loads(r.read().decode())["transfers"] if t["id"] == text_tid)
                    if cur_t["state"] == "DONE":
                        break
                    time.sleep(0.05)
                self.assertEqual(cur_t["state"], "DONE")

                # 6. Remote browser proxy (/api/v1/remote/files & /api/v1/remote/download)
                q = urllib.parse.urlencode({"baseUrl": base_b, "path": "Media"})
                with urllib.request.urlopen(f"{base_a}/api/v1/remote/files?{q}", timeout=5) as r:
                    rem = json.loads(r.read().decode())
                self.assertEqual(len(rem["entries"]), 1)
                self.assertEqual(rem["entries"][0]["name"], "demo.bin")

                # 7. HTTP 206 Partial Content + Streaming ZIP + curl PUT/DELETE
                req206 = urllib.request.Request(f"{base_b}/api/drive/stream?path=Media/demo.bin", headers={"Range": "bytes=0-21"})
                with urllib.request.urlopen(req206, timeout=5) as r:
                    self.assertEqual(r.status, 206)
                    self.assertEqual(r.read(), b"DirectDrop-Range-Test-")

                with urllib.request.urlopen(f"{base_b}/api/drive/zip?path=Media", timeout=5) as r:
                    with zipfile.ZipFile(io.BytesIO(r.read())) as zf:
                        self.assertIsNone(zf.testzip())
                        self.assertEqual(zf.read("Media/demo.bin"), sample_bytes)

                conn = http.client.HTTPConnection("127.0.0.1", port_b, timeout=5)
                conn.request("PUT", "/Media/cli_note.txt", body=b"hello from curl")
                resp = conn.getresponse(); resp.read()
                self.assertEqual(resp.status, 201)
                conn.request("DELETE", "/Media/cli_note.txt")
                resp = conn.getresponse(); resp.read()
                self.assertEqual(resp.status, 200)
                conn.close()
            finally:
                srv_a.stop()
                srv_b.stop()


if __name__ == "__main__":
    unittest.main(verbosity=2)
