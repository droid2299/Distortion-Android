#!/usr/bin/env python3
"""Shared non-production Android target resolution for Distortion device harnesses.

Resolves exact ADB serial, non-production package ID, app UID, and engine PID once,
refusing missing, ambiguous, unrelated, or stable production targets before any
side effects occur.
"""
from __future__ import annotations

from dataclasses import dataclass
import glob
import os
import re
import shutil
import struct
import subprocess
from typing import Callable, Optional, Sequence
import zipfile


DEFAULT_DEBUG_PACKAGE = "app.distortion.music.beta.dev"
AUTOMIX_LAB_PACKAGE = "app.distortion.music.automixlab"
RECEIVER_ACTION = "app.myspoti.TEST"

ALLOWED_NONPROD_PACKAGES = frozenset({
    "app.distortion.music.beta.dev",
    "app.distortion.music.beta",
    "app.distortion.music.automixlab",
    "app.distortion.music.automixlab.dev",
})

FORBIDDEN_STABLE_PACKAGES = frozenset({
    "app.distortion.music",
    "app.myspoti",
    "app.myspoti.stable",
})


class DeviceTargetError(RuntimeError):
    """Raised when serial, package, UID, or engine process cannot be safely resolved."""


@dataclass(frozen=True)
class DeviceTarget:
    serial: str
    package: str
    uid: str
    receiver_action: str = RECEIVER_ACTION
    engine_process_names: tuple[str, ...] = ()

    def __post_init__(self) -> None:
        if not self.engine_process_names:
            object.__setattr__(self, "engine_process_names", (self.package, f"{self.package}:engine"))


def resolve_adb() -> str:
    """Finds the adb executable across env vars, Android SDK, and PATH."""
    if os.environ.get("ADB"):
        return os.environ["ADB"]
    for sdk_env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk = os.environ.get(sdk_env)
        if sdk:
            for name in ("adb.exe", "adb"):
                candidate = os.path.join(sdk, "platform-tools", name)
                if os.path.isfile(candidate):
                    return candidate
    found = shutil.which("adb")
    if found:
        return found
    return os.path.expanduser("~/android-sdk/platform-tools/adb")


ADB = resolve_adb()

AdbRunner = Callable[[Optional[str], Sequence[str]], str]


def default_adb_runner(serial: Optional[str], args: Sequence[str], *, timeout: int = 60) -> str:
    cmd = [resolve_adb()] + (["-s", serial] if serial else []) + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if r.returncode != 0:
        raise DeviceTargetError(f"adb {' '.join(args)} failed: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout.strip()


def validate_nonprod_package(package: str) -> str:
    """Ensures package is an approved non-production Distortion variant (never stable)."""
    pkg = (package or "").strip()
    if not pkg:
        raise DeviceTargetError("Missing target package name.")
    if pkg in FORBIDDEN_STABLE_PACKAGES:
        raise DeviceTargetError(
            f"Refusing to target stable/production package '{pkg}'. Use a non-production build "
            f"({', '.join(sorted(ALLOWED_NONPROD_PACKAGES))})."
        )
    if pkg not in ALLOWED_NONPROD_PACKAGES:
        raise DeviceTargetError(
            f"Unsupported target package '{pkg}'. Allowed non-production packages: "
            f"{', '.join(sorted(ALLOWED_NONPROD_PACKAGES))}."
        )
    return pkg


def _find_aapt2() -> Optional[str]:
    for sdk_env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk = os.environ.get(sdk_env)
        if not sdk:
            continue
        matches = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2*")), reverse=True)
        for m in matches:
            if os.path.isfile(m):
                return m
    return shutil.which("aapt2")


def _parse_axml_package(data: bytes) -> Optional[str]:
    """Pure-Python fallback parser extracting manifest@package from binary AndroidManifest.xml."""
    if len(data) < 8:
        return None
    chunk_type, header_size, _total_size = struct.unpack_from("<HHI", data, 0)
    if chunk_type != 0x0003:  # RES_XML_TYPE
        return None

    strings: list[str] = []
    pos = header_size
    while pos + 8 <= len(data):
        ctype, chdr, csize = struct.unpack_from("<HHI", data, pos)
        if csize < 8 or pos + csize > len(data):
            break
        if ctype == 0x0001:  # RES_STRING_POOL_TYPE
            string_count, _style_count, flags, strings_start, _styles_start = struct.unpack_from(
                "<IIIII", data, pos + 8
            )
            is_utf8 = bool(flags & (1 << 8))
            offsets = struct.unpack_from(f"<{string_count}I", data, pos + chdr)
            pool_base = pos + strings_start
            for off in offsets:
                spos = pool_base + off
                if spos >= pos + csize:
                    strings.append("")
                    continue
                if is_utf8:
                    # UTF-16 length (1-2 bytes) then UTF-8 byte length (1-2 bytes)
                    b0 = data[spos]
                    spos += 2 if (b0 & 0x80) else 1
                    b1 = data[spos]
                    if b1 & 0x80:
                        slen = ((b1 & 0x7F) << 8) | data[spos + 1]
                        spos += 2
                    else:
                        slen = b1
                        spos += 1
                    strings.append(data[spos : spos + slen].decode("utf-8", errors="replace"))
                else:
                    u16 = struct.unpack_from("<H", data, spos)[0]
                    if u16 & 0x8000:
                        u16 = ((u16 & 0x7FFF) << 16) | struct.unpack_from("<H", data, spos + 2)[0]
                        spos += 4
                    else:
                        spos += 2
                    strings.append(data[spos : spos + u16 * 2].decode("utf-16le", errors="replace"))
        elif ctype == 0x0102:  # RES_XML_START_ELEMENT_TYPE
            if pos + 36 > len(data):
                break
            _ns_idx, name_idx, attr_start, attr_size, attr_count = struct.unpack_from(
                "<iiHHH", data, pos + 16
            )
            elem_name = strings[name_idx] if 0 <= name_idx < len(strings) else ""
            if elem_name == "manifest":
                attr_pos = pos + 16 + attr_start
                for _ in range(attr_count):
                    if attr_pos + 20 > pos + csize:
                        break
                    _ans, aname_idx, raw_val_idx, _vsize, _vzero, vtype, vdata = struct.unpack_from(
                        "<iiiHBBi", data, attr_pos
                    )
                    aname = strings[aname_idx] if 0 <= aname_idx < len(strings) else ""
                    if aname == "package":
                        if 0 <= raw_val_idx < len(strings):
                            return strings[raw_val_idx]
                        if vtype == 0x03 and 0 <= vdata < len(strings):
                            return strings[vdata]
                    attr_pos += attr_size
        pos += csize
    return None


def extract_apk_package(apk_path: str) -> str:
    """Extracts and validates the non-production applicationId from an APK artifact."""
    if not apk_path or not os.path.isfile(apk_path):
        raise DeviceTargetError(f"APK artifact not found: {apk_path}")

    pkg: Optional[str] = None
    aapt2 = _find_aapt2()
    if aapt2:
        r = subprocess.run([aapt2, "dump", "badging", apk_path], capture_output=True, text=True, timeout=30)
        if r.returncode == 0:
            m = re.search(r"package:\s+name='([^']+)'", r.stdout)
            if m:
                pkg = m.group(1)

    if not pkg:
        try:
            with zipfile.ZipFile(apk_path, "r") as zf:
                manifest_bytes = zf.read("AndroidManifest.xml")
        except (OSError, KeyError, zipfile.BadZipFile) as exc:
            raise DeviceTargetError(f"Cannot read AndroidManifest.xml from APK '{apk_path}': {exc}") from exc
        pkg = _parse_axml_package(manifest_bytes)

    if not pkg:
        raise DeviceTargetError(f"Could not extract package name from APK '{apk_path}'.")
    return validate_nonprod_package(pkg)


def list_connected_devices(adb_runner: AdbRunner = default_adb_runner) -> list[str]:
    out = adb_runner(None, ["devices"])
    devices: list[str] = []
    for line in out.splitlines()[1:]:
        parts = line.strip().split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append(parts[0])
    return devices


def resolve_serial(
    explicit_serial: Optional[str] = None,
    adb_runner: AdbRunner = default_adb_runner,
) -> str:
    """Resolves a single target ADB serial, requiring --serial whenever multiple devices exist."""
    devices = list_connected_devices(adb_runner)
    if explicit_serial:
        serial = explicit_serial.strip()
        if serial not in devices:
            raise DeviceTargetError(
                f"Requested device serial '{serial}' is not connected in 'device' state "
                f"(connected: {', '.join(devices) or 'none'})."
            )
        return serial
    if not devices:
        raise DeviceTargetError("No connected Android device found.")
    if len(devices) > 1:
        raise DeviceTargetError(
            f"Multiple Android devices connected ({', '.join(devices)}); "
            "pass --serial explicitly to avoid targeting the wrong device."
        )
    return devices[0]


def list_installed_packages_with_uid(
    serial: str,
    adb_runner: AdbRunner = default_adb_runner,
) -> dict[str, str]:
    """Returns exact {package_name: uid} for installed packages on [serial]."""
    out = adb_runner(serial, ["shell", "pm", "list", "packages", "-U"])
    result: dict[str, str] = {}
    for line in out.splitlines():
        m = re.match(r"^package:(\S+)\s+uid:(\d+)\b", line.strip())
        if m:
            result[m.group(1)] = m.group(2)
    return result


def resolve_target(
    *,
    serial: Optional[str] = None,
    package: Optional[str] = None,
    apk_path: Optional[str] = None,
    require_installed: bool = True,
    adb_runner: AdbRunner = default_adb_runner,
) -> DeviceTarget:
    """Resolves exact (serial, non-prod package, uid) and aborts on any ambiguity or stable target."""
    resolved_serial = resolve_serial(serial, adb_runner=adb_runner)

    apk_pkg = extract_apk_package(apk_path) if apk_path else None
    explicit_pkg = validate_nonprod_package(package) if package else None
    if apk_pkg and explicit_pkg and apk_pkg != explicit_pkg:
        raise DeviceTargetError(
            f"APK package '{apk_pkg}' disagrees with explicit --package '{explicit_pkg}'."
        )

    installed = list_installed_packages_with_uid(resolved_serial, adb_runner=adb_runner)
    resolved_pkg = apk_pkg or explicit_pkg
    if not resolved_pkg:
        installed_nonprod = sorted(p for p in installed if p in ALLOWED_NONPROD_PACKAGES)
        if not installed_nonprod:
            raise DeviceTargetError(
                f"No supported non-production Distortion package installed on '{resolved_serial}' "
                f"(allowed: {', '.join(sorted(ALLOWED_NONPROD_PACKAGES))})."
            )
        if len(installed_nonprod) > 1:
            raise DeviceTargetError(
                f"Ambiguous non-production packages installed on '{resolved_serial}' "
                f"({', '.join(installed_nonprod)}); pass --package or --apk explicitly."
            )
        resolved_pkg = installed_nonprod[0]

    resolved_pkg = validate_nonprod_package(resolved_pkg)
    uid = installed.get(resolved_pkg, "")
    if require_installed and not uid:
        raise DeviceTargetError(
            f"Target package '{resolved_pkg}' is not installed on '{resolved_serial}'."
        )
    return DeviceTarget(serial=resolved_serial, package=resolved_pkg, uid=uid)


def _uid_matches(ps_uid: str, expected_uid: str) -> bool:
    """Matches Android UID formats like 'u0_a231' or numeric '10231' against expected numeric UID."""
    if not expected_uid:
        return True
    if not ps_uid:
        return False
    if ps_uid == expected_uid:
        return True
    m = re.match(r"^u(\d+)_a(\d+)$", ps_uid)
    if m:
        numeric = str(int(m.group(1)) * 100000 + 10000 + int(m.group(2)))
        return numeric == expected_uid
    return False


def find_app_pids(
    target: DeviceTarget,
    adb_runner: AdbRunner = default_adb_runner,
) -> list[str]:
    """Returns PIDs whose process name matches target.package (and UID when present)."""
    ps = adb_runner(target.serial, ["shell", "ps", "-A", "-o", "UID,PID,NAME"])
    pids: list[str] = []
    for line in ps.splitlines()[1:]:
        parts = line.split()
        if len(parts) < 3:
            continue
        ps_uid, pid, name = parts[0], parts[1], parts[-1]
        if name == target.package and _uid_matches(ps_uid, target.uid):
            pids.append(pid)
    return pids


def find_engine_pid(
    target: DeviceTarget,
    adb_runner: AdbRunner = default_adb_runner,
) -> str:
    """Finds the exact WebView DevTools engine PID for [target], ignoring unrelated processes."""
    ps = adb_runner(target.serial, ["shell", "ps", "-A", "-o", "UID,PID,NAME"])
    unix = adb_runner(target.serial, ["shell", "cat", "/proc/net/unix"])
    devtools_pids = set(re.findall(r"webview_devtools_remote_(\d+)(?:\s|$)", unix))
    matches: list[str] = []
    for line in ps.splitlines()[1:]:
        parts = line.split()
        if len(parts) < 3:
            continue
        ps_uid, pid, name = parts[0], parts[1], parts[-1]
        if name not in target.engine_process_names:
            continue
        if not _uid_matches(ps_uid, target.uid):
            continue
        if pid in devtools_pids:
            matches.append(pid)
    if not matches:
        raise DeviceTargetError(
            f"No running WebView engine process found for '{target.package}' on '{target.serial}'."
        )
    if len(matches) > 1:
        raise DeviceTargetError(
            f"Multiple WebView engine processes found for '{target.package}' on '{target.serial}': "
            f"{', '.join(matches)}."
        )
    return matches[0]


def receiver_broadcast_args(target: DeviceTarget, cmd: str, **extras: object) -> list[str]:
    """Builds exact `adb shell am broadcast` arguments retaining RECEIVER_ACTION."""
    args = [
        "shell", "am", "broadcast",
        "-a", target.receiver_action,
        "-p", target.package,
        "--es", "cmd", cmd,
    ]
    for k, v in extras.items():
        if isinstance(v, int) and not isinstance(v, bool):
            args += ["--el", k, str(v)]
        else:
            args += ["--es", k, str(v)]
    return args
