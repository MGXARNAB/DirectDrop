"""Automated end-to-end test suite for DirectDrop PC v2.1.1."""

from __future__ import annotations

import http.client
import io
import json
import os
import socket
import tempfile
import threading
import time
import unittest
import urllib.request
import zipfile

from directdrop_pc import crypto_e2e
from directdrop_pc.config import ConfigStore, QUICK_SAVE_ALL
from directdrop_pc.discovery import DiscoveryDaemon
from directdrop_pc.drive import LocalDriveManager
from directdrop_pc.http_server import DirectDropHttpServer
from directdrop_pc.qr import make_qr_matrix
from directdrop_pc.security import ClientAccessManager, hash_password, safe_join_inside, verify_password
from directdrop_pc.transfers import DirectTransferManager
from directdrop_pc.web_ui import get_web_asset


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class TestDirectDropPC(unittest.TestCase):
    def test_e2e_crypto_wire_compat_and_backends(self):
        # 1. Verify our pure-Python P-256 SPKI & ECDH matches OpenSSL/cryptography byte-for-byte
        kp_a = crypto_e2e.generate_ephemeral_keypair()
        kp_b = crypto_e2e.generate_ephemeral_keypair()
        self.assertEqual(len(kp_a.public_spki_der()), 91)

        key_ab = crypto_e2e.derive_session_key(kp_a, kp_b.public_key_b64(), "offer-42")
        key_ba = crypto_e2e.derive_session_key(kp_b, kp_a.public_key_b64(), "offer-42")
        self.assertEqual(len(key_ab), 32)
        self.assertEqual(key_ab, key_ba)

        # Cross-verify against cryptography library's SECP256R1 SPKI loader
        from cryptography.hazmat.primitives.asymmetric import ec
        from cryptography.hazmat.primitives import serialization
        pub_a = serialization.load_der_public_key(kp_a.public_spki_der())
        priv_b = ec.derive_private_key(kp_b.priv_scalar, ec.SECP256R1())
        shared_ref = priv_b.exchange(ec.ECDH(), pub_a)
        key_ref = crypto_e2e.hkdf_sha256(shared_ref, b"offer-42", crypto_e2e.HKDF_INFO, 32)
        self.assertEqual(key_ab, key_ref)

        # 2. Multi-chunk (> 256 KB) stream encrypt & decrypt
        payload = os.urandom(310 * 1024 + 17)
        ct_buf = io.BytesIO()
        sent = crypto_e2e.encrypt_stream(io.BytesIO(payload), ct_buf, key_ab, "offer-42", 0)
        self.assertEqual(sent, len(payload))
        self.assertTrue(ct_buf.getvalue().startswith(b"DDE1"))

        pt_buf = io.BytesIO()
        recvd = crypto_e2e.decrypt_stream(io.BytesIO(ct_buf.getvalue()), pt_buf, key_ba, "offer-42", 0)
        self.assertEqual(recvd, len(payload))
        self.assertEqual(pt_buf.getvalue(), payload)

        # 3. Verify OpenSSL ctypes fallback decrypts cryptography-encrypted stream cleanly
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

        # 4. Tamper detection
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

    def test_web_ui_and_github_pages_fullscreen_assets(self):
        html = get_web_asset("index.html").decode("utf-8")
        manifest = json.loads(get_web_asset("manifest.webmanifest").decode("utf-8"))
        self.assertEqual(manifest["display"], "fullscreen")
        self.assertIn("requestFullscreen", html)
        self.assertIn("github.io", html)
        self.assertIn("Live on Wi-Fi", html)
        self.assertIn("manifest.webmanifest", html)

    def test_live_http_cross_connect_e2e_and_drive(self):
        with tempfile.TemporaryDirectory() as td:
            share_dir = os.path.join(td, "shared")
            dl_a = os.path.join(td, "dl_a")
            dl_b = os.path.join(td, "dl_b")
            os.makedirs(share_dir)
            os.makedirs(dl_a)
            os.makedirs(dl_b)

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
            cfg_b.quick_save_mode = QUICK_SAVE_ALL
            cfg_b.add_shared_folder(share_dir, "Media")

            drive_b = LocalDriveManager(cfg_b)
            acc_b = ClientAccessManager(False)
            tx_b = DirectTransferManager(cfg_b)
            disc_b = DiscoveryDaemon(cfg_b)
            srv_b = DirectDropHttpServer(cfg_b, drive_b, acc_b, tx_b, disc_b, port=port_b)
            srv_b.start()

            tx_a = DirectTransferManager(cfg_a)

            try:
                base_b = f"http://127.0.0.1:{port_b}"

                # 1. /api/v1/info & Web UI at /
                with urllib.request.urlopen(f"{base_b}/api/v1/info", timeout=5) as r:
                    info = json.loads(r.read().decode())
                    self.assertEqual(info["app"], "DirectDrop")
                    self.assertEqual(info["protocol"], "dd-e2e-v1")
                    self.assertTrue(info["driveEnabled"])

                with urllib.request.urlopen(f"{base_b}/", timeout=5) as r:
                    self.assertIn("text/html", r.headers.get("Content-Type", ""))
                    self.assertIn(b"requestFullscreen", r.read())

                # 2. HTTP 206 Partial Content byte-range streaming
                req = urllib.request.Request(f"{base_b}/api/drive/stream?path=Media/demo.bin", headers={"Range": "bytes=0-21"})
                with urllib.request.urlopen(req, timeout=5) as r:
                    self.assertEqual(r.status, 206)
                    self.assertEqual(r.read(), b"DirectDrop-Range-Test-")

                # 3. On-the-fly streaming ZIP download
                with urllib.request.urlopen(f"{base_b}/api/drive/zip?path=Media", timeout=5) as r:
                    zbytes = r.read()
                with zipfile.ZipFile(io.BytesIO(zbytes)) as zf:
                    self.assertIsNone(zf.testzip())
                    self.assertEqual(zf.read("Media/demo.bin"), sample_bytes)

                # 4. Encrypted dd-e2e-v1 chunked file transfer (Sender A -> Receiver B)
                src_file = os.path.join(td, "hello_e2e.dat")
                e2e_payload = os.urandom(300 * 1024 + 9)
                with open(src_file, "wb") as f:
                    f.write(e2e_payload)

                item = tx_a.send_files_to_peer(base_b, "Receiver-PC", [src_file])
                self.assertIsNotNone(item)
                for _ in range(80):
                    if item.state in ("DONE", "FAILED", "CANCELED", "DECLINED"):
                        break
                    time.sleep(0.05)
                self.assertEqual(item.state, "DONE", f"Transfer failed: {item.message}")
                saved_path = os.path.join(dl_b, "hello_e2e.dat")
                self.assertTrue(os.path.isfile(saved_path))
                with open(saved_path, "rb") as f:
                    self.assertEqual(f.read(), e2e_payload)

                # 5. Encrypted text/link push
                t_item = tx_a.send_text_to_peer(base_b, "Receiver-PC", "https://mgxarnab.github.io/DirectDrop/")
                for _ in range(60):
                    if t_item.state in ("DONE", "FAILED"):
                        break
                    time.sleep(0.05)
                self.assertEqual(t_item.state, "DONE", f"Text push failed: {t_item.message}")
                rec_texts = [t.received_text for t in tx_b.get_snapshot() if t.received_text]
                self.assertIn("https://mgxarnab.github.io/DirectDrop/", rec_texts)

                # 6. Receive PIN enforcement
                cfg_b.set_receive_pin("2468")
                pin_needed = []
                tx_a.on_pin_required = lambda it: pin_needed.append(it)
                p_item = tx_a.send_text_to_peer(base_b, "Receiver-PC", "secret-msg")
                for _ in range(40):
                    if p_item.state == "FAILED":
                        break
                    time.sleep(0.05)
                self.assertEqual(len(pin_needed), 1)
                tx_a.retry_with_pin(p_item.id, "2468")
                for _ in range(60):
                    if p_item.state == "DONE":
                        break
                    time.sleep(0.05)
                self.assertEqual(p_item.state, "DONE")

                # 7. Clipboard paste & curl PUT/DELETE
                conn = http.client.HTTPConnection("127.0.0.1", port_b, timeout=5)
                conn.request("PUT", "/Media/cli_note.txt", body=b"hello from curl")
                resp = conn.getresponse()
                resp.read()
                self.assertEqual(resp.status, 201)
                self.assertTrue(os.path.isfile(os.path.join(share_dir, "cli_note.txt")))

                conn.request("DELETE", "/Media/cli_note.txt")
                resp = conn.getresponse()
                resp.read()
                self.assertEqual(resp.status, 200)
                self.assertFalse(os.path.exists(os.path.join(share_dir, "cli_note.txt")))
                conn.close()
            finally:
                srv_b.stop()


if __name__ == "__main__":
    unittest.main(verbosity=2)
