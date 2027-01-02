#!/usr/bin/env python3
"""Unit tests for BUG-040: non-production Android target resolution across device harnesses.

Covers:
- TC-BUG-040A: Exact UID, PID, and receiver action resolution in beta.dev and automixlab variants,
  plus APK manifest extraction and propagation through cdp, playback_test, qa, and tap_latency.
- TC-BUG-040B: Two connected devices without --serial, unrelated running processes, stable
  production targets, ambiguous installed variants, and missing targets all fail fast before any
  adb side effects occur.
"""
from __future__ import annotations

import os
import pathlib
import struct
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

TOOLS_DIR = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS_DIR))

import cdp  # noqa: E402
import device_target as dt  # noqa: E402
import playback_test as pt  # noqa: E402
import qa  # noqa: E402
import tap_latency  # noqa: E402


def _build_minimal_axml_manifest(package_name: str) -> bytes:
    """Builds a minimal valid binary AndroidManifest.xml with manifest@package."""
    strings = ["manifest", "package", package_name]
    encoded = []
    offsets = []
    cursor = 0
    for s in strings:
        raw = s.encode("utf-8")
        entry = bytes([len(s), len(raw)]) + raw + b"\x00"
        offsets.append(cursor)
        encoded.append(entry)
        cursor += len(entry)
    blob = b"".join(encoded)
    while len(blob) % 4 != 0:
        blob += b"\x00"

    sp_header = 28
    strings_start = sp_header + 4 * len(strings)
    sp_size = strings_start + len(blob)
    sp_chunk = (
        struct.pack("<HHI", 0x0001, sp_header, sp_size)
        + struct.pack("<IIIII", len(strings), 0, 1 << 8, strings_start, 0)
        + struct.pack(f"<{len(strings)}I", *offsets)
        + blob
    )

    # Start element "manifest" with 1 attribute: package=package_name (string index 2)
    attr = struct.pack("<iiiHBBi", -1, 1, 2, 8, 0, 0x03, 2)
    elem_header = 16
    elem_body = struct.pack("<iiHHHHHH", -1, 0, 20, 20, 1, 0, 0, 0) + attr
    elem_chunk = struct.pack("<HHI", 0x0102, elem_header, elem_header + len(elem_body)) + struct.pack("<ii", 1, -1) + elem_body

    total = 8 + len(sp_chunk) + len(elem_chunk)
    return struct.pack("<HHI", 0x0003, 8, total) + sp_chunk + elem_chunk


def _write_fake_apk(tmpdir: str, filename: str, package_name: str) -> str:
    path = os.path.join(tmpdir, filename)
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("AndroidManifest.xml", _build_minimal_axml_manifest(package_name))
    return path


class FakeAdb:
    """Deterministic fake adb command recorder asserting zero side effects on failure."""

    SIDE_EFFECT_PREFIXES = ("force-stop", "broadcast", "monkey", "start-foreground-service", "input", "forward", "install")

    def __init__(self, *, devices: list[str], packages: dict[str, dict[str, str]], ps: dict[str, str], unix: dict[str, str]):
        self.devices = devices
        self.packages = packages
        self.ps = ps
        self.unix = unix
        self.calls: list[tuple[str | None, tuple[str, ...]]] = []

    def __call__(self, serial: str | None, args: list[str] | tuple[str, ...]) -> str:
        targs = tuple(args)
        self.calls.append((serial, targs))
        if targs == ("devices",):
            lines = ["List of devices attached"] + [f"{d}\tdevice" for d in self.devices]
            return "\n".join(lines)
        if targs == ("shell", "pm", "list", "packages", "-U"):
            pkgs = self.packages.get(serial or "", {})
            return "\n".join(f"package:{p} uid:{u}" for p, u in pkgs.items())
        if targs == ("shell", "ps", "-A", "-o", "UID,PID,NAME"):
            return self.ps.get(serial or "", "UID PID NAME")
        if targs == ("shell", "cat", "/proc/net/unix"):
            return self.unix.get(serial or "", "")
        raise AssertionError(f"Unexpected fake adb call: serial={serial!r} args={targs!r}")

    def has_side_effects(self) -> bool:
        for _serial, args in self.calls:
            joined = " ".join(args)
            if any(token in joined for token in self.SIDE_EFFECT_PREFIXES):
                return True
        return False


class DeviceTargetTests(unittest.TestCase):

    def setUp(self) -> None:
        self._orig_pt_serial = pt.SERIAL
        self._orig_pt_pkg = pt.PKG
        self._orig_pt_target = pt.TARGET
        self._orig_qa_pkg = qa.PKG
        self._orig_tap_pkg = tap_latency.PKG

    def tearDown(self) -> None:
        pt.SERIAL = self._orig_pt_serial
        pt.PKG = self._orig_pt_pkg
        pt.TARGET = self._orig_pt_target
        qa.PKG = self._orig_qa_pkg
        tap_latency.PKG = self._orig_tap_pkg

    # ── TC-BUG-040A: Primary positive paths (beta.dev, automixlab, APK badging, receiver action) ──

    def test_tc_bug_040a_resolves_beta_dev_uid_pid_and_receiver_action(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={
                "emulator-5554": {
                    "app.distortion.music": "10210",
                    "app.distortion.music.beta.dev": "10231",
                }
            },
            ps={
                "emulator-5554": "\n".join([
                    "UID PID NAME",
                    "u0_a210 1111 app.distortion.music",
                    "u0_a231 2222 app.distortion.music.beta.dev",
                    "u0_a231 2223 app.distortion.music.beta.dev:engine",
                ])
            },
            unix={
                "emulator-5554": "\n".join([
                    "0000: @webview_devtools_remote_1111",
                    "0000: @webview_devtools_remote_2223",
                ])
            },
        )
        target = dt.resolve_target(adb_runner=fake)
        self.assertEqual("emulator-5554", target.serial)
        self.assertEqual("app.distortion.music.beta.dev", target.package)
        self.assertEqual("10231", target.uid)
        self.assertEqual("app.myspoti.TEST", target.receiver_action)

        self.assertEqual(["2222"], dt.find_app_pids(target, adb_runner=fake))
        self.assertEqual("2223", dt.find_engine_pid(target, adb_runner=fake))

        bcast = dt.receiver_broadcast_args(target, "play", track="spotify:track:1", ms=5000)
        self.assertEqual(
            [
                "shell", "am", "broadcast",
                "-a", "app.myspoti.TEST",
                "-p", "app.distortion.music.beta.dev",
                "--es", "cmd", "play",
                "--es", "track", "spotify:track:1",
                "--el", "ms", "5000",
            ],
            bcast,
        )

    def test_tc_bug_040a_resolves_automixlab_from_apk_and_matches_main_process_engine(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = _write_fake_apk(tmp, "lab-debug.apk", "app.distortion.music.automixlab")
            fake = FakeAdb(
                devices=["emulator-5554"],
                packages={
                    "emulator-5554": {
                        "app.distortion.music.beta.dev": "10231",
                        "app.distortion.music.automixlab": "10244",
                    }
                },
                ps={
                    "emulator-5554": "\n".join([
                        "UID PID NAME",
                        "u0_a231 3001 app.distortion.music.beta.dev",
                        "u0_a244 4002 app.distortion.music.automixlab",
                    ])
                },
                unix={
                    "emulator-5554": "@webview_devtools_remote_3001\n@webview_devtools_remote_4002"
                },
            )
            with mock.patch.object(dt, "_find_aapt2", return_value=None):
                target = dt.resolve_target(apk_path=apk, adb_runner=fake)
            self.assertEqual("app.distortion.music.automixlab", target.package)
            self.assertEqual("10244", target.uid)
            self.assertEqual("4002", dt.find_engine_pid(target, adb_runner=fake))

    def test_tc_bug_040a_all_four_harnesses_avoid_obsolete_package_literal(self) -> None:
        self.assertEqual("app.distortion.music.beta.dev", pt.PKG)
        self.assertEqual("app.distortion.music.beta.dev", qa.PKG)
        self.assertEqual("app.distortion.music.beta.dev", tap_latency.PKG)
        self.assertNotIn("app.distortion.music", pt.OTHERS)
        self.assertNotIn("app.myspoti", pt.OTHERS)
        for name in ("cdp.py", "playback_test.py", "qa.py", "tap_latency.py"):
            src = (TOOLS_DIR / name).read_text(encoding="utf-8")
            self.assertNotIn('"app.myspoti.dev"', src, f"{name} must not hardcode obsolete app.myspoti.dev")
            self.assertNotIn('"app.myspoti.stable"', src, f"{name} must not hardcode obsolete app.myspoti.stable")

    # ── TC-BUG-040B: Boundary / Edge Oracle (two devices, unrelated process, stable target, ambiguity) ──

    def test_tc_bug_040b_two_devices_requires_explicit_serial_before_side_effects(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554", "58191FDCQ005SZ"],
            packages={
                "emulator-5554": {"app.distortion.music.beta.dev": "10231"},
                "58191FDCQ005SZ": {"app.distortion.music.beta.dev": "10310"},
            },
            ps={},
            unix={},
        )
        with self.assertRaisesRegex(dt.DeviceTargetError, "Multiple Android devices connected"):
            pt.configure_target(serial=None, adb_runner=fake)
        self.assertFalse(fake.has_side_effects(), "Must fail before any adb side effects")

        # Explicit serial succeeds and pins the exact device UID.
        target = pt.configure_target(serial="emulator-5554", adb_runner=fake)
        self.assertEqual("emulator-5554", target.serial)
        self.assertEqual("10231", target.uid)

    def test_tc_bug_040b_unrelated_running_process_rejected_by_engine_pid_lookup(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={
                "emulator-5554": {
                    "app.distortion.music": "10210",
                    "app.distortion.music.beta.dev": "10231",
                }
            },
            ps={
                "emulator-5554": "\n".join([
                    "UID PID NAME",
                    "u0_a210 9001 app.distortion.music",
                    "u0_a299 9002 app.myspoti.dev",
                    "u0_a300 9003 com.spotify.music",
                ])
            },
            unix={
                "emulator-5554": "\n".join([
                    "@webview_devtools_remote_9001",
                    "@webview_devtools_remote_9002",
                    "@webview_devtools_remote_9003",
                ])
            },
        )
        target = dt.resolve_target(serial="emulator-5554", adb_runner=fake)
        with self.assertRaisesRegex(dt.DeviceTargetError, "No running WebView engine process"):
            dt.find_engine_pid(target, adb_runner=fake)
        self.assertFalse(fake.has_side_effects())

    def test_tc_bug_040b_stable_production_package_and_apk_refused_before_side_effects(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={"emulator-5554": {"app.distortion.music": "10210"}},
            ps={},
            unix={},
        )
        for forbidden in ("app.distortion.music", "app.myspoti", "app.myspoti.stable"):
            with self.assertRaisesRegex(dt.DeviceTargetError, "Refusing to target stable"):
                dt.resolve_target(serial="emulator-5554", package=forbidden, adb_runner=fake)
        self.assertFalse(fake.has_side_effects())

        with tempfile.TemporaryDirectory() as tmp:
            stable_apk = _write_fake_apk(tmp, "stable.apk", "app.distortion.music")
            with mock.patch.object(dt, "_find_aapt2", return_value=None):
                with self.assertRaisesRegex(dt.DeviceTargetError, "Refusing to target stable"):
                    dt.resolve_target(serial="emulator-5554", apk_path=stable_apk, adb_runner=fake)
        self.assertFalse(fake.has_side_effects())

    def test_tc_bug_040b_ambiguous_nonprod_packages_require_explicit_selection(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={
                "emulator-5554": {
                    "app.distortion.music.beta.dev": "10231",
                    "app.distortion.music.automixlab": "10244",
                }
            },
            ps={},
            unix={},
        )
        with self.assertRaisesRegex(dt.DeviceTargetError, "Ambiguous non-production packages"):
            dt.resolve_target(serial="emulator-5554", adb_runner=fake)
        self.assertFalse(fake.has_side_effects())

    def test_tc_bug_040b_apk_and_explicit_package_mismatch_fails_fast(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = _write_fake_apk(tmp, "beta.apk", "app.distortion.music.beta.dev")
            fake = FakeAdb(
                devices=["emulator-5554"],
                packages={"emulator-5554": {"app.distortion.music.beta.dev": "10231"}},
                ps={},
                unix={},
            )
            with mock.patch.object(dt, "_find_aapt2", return_value=None):
                with self.assertRaisesRegex(dt.DeviceTargetError, "disagrees"):
                    dt.resolve_target(
                        serial="emulator-5554",
                        package="app.distortion.music.automixlab",
                        apk_path=apk,
                        adb_runner=fake,
                    )
        self.assertFalse(fake.has_side_effects())

    def test_tc_bug_040b_engine_pid_does_not_prefix_match_longer_devtools_pid(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={"emulator-5554": {"app.distortion.music.beta.dev": "10231"}},
            ps={
                "emulator-5554": "\n".join([
                    "UID PID NAME",
                    "u0_a231 123 app.distortion.music.beta.dev",
                    "u0_a299 1234 com.other.browser",
                ])
            },
            unix={
                "emulator-5554": "0000: 00000002 00000000 00010000 0001 01 12345 @webview_devtools_remote_1234"
            },
        )
        target = dt.resolve_target(serial="emulator-5554", adb_runner=fake)
        with self.assertRaisesRegex(dt.DeviceTargetError, "No running WebView engine process"):
            dt.find_engine_pid(target, adb_runner=fake)
        self.assertFalse(fake.has_side_effects())

    def test_tc_bug_040a_disambiguates_beta_vs_beta_dev_exact_uid_and_process(self) -> None:
        fake = FakeAdb(
            devices=["emulator-5554"],
            packages={
                "emulator-5554": {
                    "app.distortion.music.beta": "10230",
                    "app.distortion.music.beta.dev": "10231",
                }
            },
            ps={
                "emulator-5554": "\n".join([
                    "UID PID NAME",
                    "u0_a230 4100 app.distortion.music.beta",
                    "u0_a231 4101 app.distortion.music.beta.dev",
                ])
            },
            unix={
                "emulator-5554": "\n".join([
                    "0000: @webview_devtools_remote_4100",
                    "0000: @webview_devtools_remote_4101",
                ])
            },
        )
        beta = dt.resolve_target(serial="emulator-5554", package="app.distortion.music.beta", adb_runner=fake)
        self.assertEqual("10230", beta.uid)
        self.assertEqual(["4100"], dt.find_app_pids(beta, adb_runner=fake))
        self.assertEqual("4100", dt.find_engine_pid(beta, adb_runner=fake))

        beta_dev = dt.resolve_target(serial="emulator-5554", package="app.distortion.music.beta.dev", adb_runner=fake)
        self.assertEqual("10231", beta_dev.uid)
        self.assertEqual(["4101"], dt.find_app_pids(beta_dev, adb_runner=fake))
        self.assertEqual("4101", dt.find_engine_pid(beta_dev, adb_runner=fake))

    def test_tc_bug_040b_missing_or_disconnected_serial_and_uninstalled_package_fail_fast(self) -> None:
        empty_adb = FakeAdb(devices=[], packages={}, ps={}, unix={})
        with self.assertRaisesRegex(dt.DeviceTargetError, "No connected Android device"):
            dt.resolve_target(adb_runner=empty_adb)
        with self.assertRaisesRegex(dt.DeviceTargetError, "is not connected"):
            dt.resolve_target(serial="emulator-5554", adb_runner=empty_adb)
        self.assertFalse(empty_adb.has_side_effects())

        clean_device = FakeAdb(devices=["emulator-5554"], packages={"emulator-5554": {}}, ps={}, unix={})
        with self.assertRaisesRegex(dt.DeviceTargetError, "No supported non-production"):
            dt.resolve_target(serial="emulator-5554", adb_runner=clean_device)
        with self.assertRaisesRegex(dt.DeviceTargetError, "is not installed"):
            dt.resolve_target(serial="emulator-5554", package="app.distortion.music.beta.dev", adb_runner=clean_device)
        self.assertFalse(clean_device.has_side_effects())

    def test_tc_bug_040a_qa_cpu_skips_empty_app_pid_and_matches_exact_renderer_package(self) -> None:
        qa.PKG = "app.distortion.music.beta"
        pt.TARGET = dt.DeviceTarget(serial="emulator-5554", package="app.distortion.music.beta", uid="10230")
        ps_out = "\n".join([
            "UID PID NAME",
            "u0_a231 5001 app.distortion.music.beta.dev",
            "u0_i10 5002 app.distortion.music.beta.dev:sandboxed_process0",
            "u0_i11 5003 app.distortion.music.beta:sandboxed_process0",
        ])
        calls: list[tuple[str, ...]] = []
        tick_calls = {"5003": 0}

        def fake_qa_adb(*args: str) -> str:
            calls.append(args)
            if args == ("shell", "ps", "-A", "-o", "UID,PID,NAME"):
                return ps_out
            if args == ("shell", "cat", "/proc/5003/stat"):
                tick_calls["5003"] += 1
                utime = 100 if tick_calls["5003"] == 1 else 150
                return " ".join(["0"] * 13 + [str(utime), "0", "0"])
            raise AssertionError(f"Unexpected qa.adb call: {args!r}")

        with mock.patch.object(qa, "adb", side_effect=fake_qa_adb), mock.patch.object(qa.time, "sleep"):
            pct = qa.cpu(1)
        self.assertEqual({"app": 0, "renderer": 50.0}, pct)
        self.assertFalse(any("/proc//stat" in " ".join(c) for c in calls))
        self.assertFalse(any("/proc/5002/stat" in " ".join(c) for c in calls))

    def test_tc_bug_040a_qa_build_on_clean_device_resolves_after_install(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = _write_fake_apk(tmp, "app-debug.apk", "app.distortion.music.beta.dev")
            installed = False

            def fake_adb(*args: str) -> str:
                nonlocal installed
                if args[:2] == ("install", "-r"):
                    installed = True
                    return "Success"
                raise AssertionError(f"Unexpected qa.adb call: {args!r}")

            def fake_runner(serial: str | None, args: list[str] | tuple[str, ...]) -> str:
                targs = tuple(args)
                if targs == ("devices",):
                    return "List of devices attached\nemulator-5554\tdevice"
                if targs == ("shell", "pm", "list", "packages", "-U"):
                    return "package:app.distortion.music.beta.dev uid:10231" if installed else ""
                raise AssertionError(f"Unexpected runner call: {targs!r}")

            out: dict[str, object] = {}
            pt.SERIAL = "emulator-5554"
            with mock.patch.object(dt, "_find_aapt2", return_value=None), \
                 mock.patch.object(qa, "adb", side_effect=fake_adb), \
                 mock.patch.object(dt, "default_adb_runner", side_effect=fake_runner):
                ok = qa.step_build(out, apk_path=apk, expected_package=None)
            self.assertTrue(ok)
            self.assertEqual("ok, installed", out["build"])
            self.assertEqual("app.distortion.music.beta.dev", qa.PKG)
            self.assertIsNotNone(pt.TARGET)
            self.assertEqual("10231", pt.TARGET.uid)


if __name__ == "__main__":
    unittest.main()
