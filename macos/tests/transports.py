#!/usr/bin/env python3
"""Exercise the Mac launcher with an isolated adb server double and a headless scrcpy double."""
import fcntl
import json
import os
from contextlib import ExitStack
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

LAUNCHER = Path(__file__).resolve().parents[1] / "farpad.command"
USB, WIFI, NEW = "USB_01", "192.0.2.1:33333", "adb-phone._adb-tls-connect._tcp"
PHONE = ["phone_123", "0123456789abcdef", "01234567-89ab-4cde-8fab-0123456789ab"]
OTHER = ["phone_456", "fedcba9876543210", "fedcba98-7654-4cde-8fab-fedcba987654"]


def stub(tool, args):
    area = Path(os.environ["FARPAD_STUB"])
    data = json.loads((area / "scenario").read_text())
    runs = (area / "sessions").read_text().splitlines()
    phones = data["phases"][min(len(runs), len(data["phases"]) - 1)]
    if tool == "scrcpy":
        if args == ["--help"]:
            print(data["scrcpy_help"])
            return 0
        serial = args[args.index("--serial") + 1]
        assert args == ["--serial", serial, "--new-display", "--flex-display", "--no-audio",
                        "--window-title=FarPad · Android desktop"], args
        with (area / "sessions").open("a") as out:
            print(serial, file=out)
        return data["exits"][len(runs)]
    if tool == "getconf":
        print(area)
        return 0
    if args == ["devices"]:
        print("List of devices attached")
        for serial in phones:
            print(serial, "device", sep="\t")
        return 0
    if args[:1] != ["-s"] or args[1] not in phones:
        return 1
    serial, command = args[1], args[2:]
    hw, android, boot = phones[serial][:3]
    if command == ["get-state"]:
        print("device")
    elif command == ["shell", "getprop ro.kernel.qemu; getprop ro.boot.qemu"]:
        if phones[serial][3:] == ["unavailable"]:
            return 1
        print("1" if len(phones[serial]) > 3 else "")
    elif command == ["shell", "getprop", "ro.serialno"]:
        print(hw)
    elif command == ["shell", "settings", "get", "secure", "android_id"]:
        print(android)
    elif command == ["shell", "cat", "/proc/sys/kernel/random/boot_id"]:
        print(boot)
    elif command[:3] == ["shell", "am", "start"]:
        assert command == ["shell", "am", "start", "--display", "0", "--activity-single-top",
                           "-W", "-n", "io.github.soulteary.farpad/.MainActivity"], command
        with (area / "controllers").open("a") as out:
            print(serial, file=out)
    else:
        raise RuntimeError(f"Unexpected stub call {command}")
    return 0


class LauncherTests(unittest.TestCase):
    def run_case(self, phases, exits, expected, *, success=True, serial=None,
                 scrcpy_help="--new-display --flex-display", active_serial=None):
        with tempfile.TemporaryDirectory() as directory, ExitStack() as handles:
            path = Path(directory)
            binaries = path / "tools with spaces"
            binaries.mkdir()
            for command in (binaries / "adb", binaries / "getconf", binaries / "scrcpy"):
                shutil.copyfile(__file__, command)
                command.chmod(0o755)
            for name in ("sessions", "controllers"):
                (path / name).touch()
            (path / "scenario").write_text(json.dumps(dict(phases=phases, exits=exits, scrcpy_help=scrcpy_help)))
            args = [str(LAUNCHER)] + ([serial] if serial else [])
            env = dict(os.environ, PATH=str(binaries) + ":" + os.environ["PATH"], FARPAD_STUB=directory)
            if active_serial:
                # Hold the first launch's actual lock while opening the second connection.
                subprocess.run([str(LAUNCHER), active_serial], env=env, capture_output=True,
                               check=True, timeout=10)
                self.assertEqual((path / "sessions").read_text().splitlines(), [active_serial])
                lock_path, = path.glob("*.lock")
                lock = handles.enter_context(lock_path.open("a"))
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            run = subprocess.run(args, env=env, text=True, capture_output=True, timeout=27)
            self.assertEqual((path / "sessions").read_text().splitlines(), expected, run.stderr)
            self.assertEqual((path / "controllers").read_text().splitlines(), expected)
            self.assertEqual(run.returncode == 0, success, run.stdout + run.stderr)

    def test_two_transports_prefer_usb(self):
        self.run_case([{WIFI: PHONE, USB: PHONE}], [0], [USB])

    def test_session_lock_across_transports_and_phones(self):
        self.run_case([{USB: PHONE, WIFI: PHONE}], [0], [USB], active_serial=USB, serial=WIFI)
        for android_id in (OTHER[1], PHONE[1]):
            with self.subTest(android_id=android_id):
                other_phone = [PHONE[0], android_id, OTHER[2]]
                self.run_case([{USB: PHONE, WIFI: other_phone}], [0, 0], [USB, WIFI],
                              active_serial=USB, serial=WIFI)

    def test_missing_flex_display_support(self):
        self.run_case([{USB: PHONE}], [], [], success=False, scrcpy_help="--new-display")

    def test_two_phones_need_selection(self):
        self.run_case([{USB: PHONE, WIFI: OTHER}], [], [], success=False)
        self.run_case([{USB: PHONE, WIFI: OTHER}], [0], [WIFI], serial=WIFI)

    def test_weak_or_conflicting_identifiers(self):
        for differing in ([PHONE[0], OTHER[1], OTHER[2]], [PHONE[0], "", PHONE[2]],
                          [PHONE[0], PHONE[1], OTHER[2]]):
            with self.subTest(differing=differing):
                self.run_case([{USB: PHONE, WIFI: differing}], [], [], success=False)

    def test_address_changes_while_another_phone_is_online(self):
        self.run_case([{WIFI: PHONE}, {USB: OTHER, NEW: PHONE}], [2, 0], [WIFI, NEW])
        self.run_case([{WIFI: PHONE}, {"192.0.2.8:5000": OTHER + ["unavailable"], NEW: PHONE}],
                      [2, 0], [WIFI, NEW])

    def test_reused_original_serial_fails(self):
        self.run_case([{WIFI: PHONE}, {WIFI: OTHER, NEW: PHONE}], [2], [WIFI], success=False)
        same_hw = [PHONE[0], OTHER[1], OTHER[2]]
        self.run_case([{WIFI: PHONE}, {WIFI: same_hw, NEW: PHONE}], [2], [WIFI], success=False)
        different_boot = [PHONE[0], PHONE[1], OTHER[2]]
        self.run_case([{WIFI: PHONE}, {WIFI: different_boot}], [2], [WIFI], success=False)

    def test_unavailable_boot_id_and_single_device_fallback(self):
        no_boot = [PHONE[0], PHONE[1], ""]
        self.run_case([{WIFI: no_boot, USB: no_boot}], [0], [USB])
        self.run_case([{USB: ["", "", ""]}], [0], [USB])

    def test_original_transport_recovers_with_or_without_boot_id(self):
        for boot_id in (PHONE[2], ""):
            with self.subTest(boot_id=boot_id):
                phone = [PHONE[0], PHONE[1], boot_id]
                self.run_case([{WIFI: phone}], [2, 0], [WIFI, WIFI])

    def test_wireless_emulator_is_ignored(self):
        self.run_case([{WIFI: PHONE + ["qemu"], USB: OTHER}], [0], [USB])

    def test_single_relaunch(self):
        self.run_case([{WIFI: PHONE}, {NEW: PHONE}], [2, 2], [WIFI, NEW], success=False)

    def test_explicit_transport_does_not_migrate(self):
        start = time.monotonic()
        self.run_case([{WIFI: PHONE}, {USB: PHONE}], [2], [WIFI], success=False, serial=WIFI)
        self.assertGreater(time.monotonic() - start, 18)


if __name__ == "__main__":
    executable = Path(sys.argv[0]).name
    if executable in ("adb", "scrcpy", "getconf"):
        sys.exit(stub(executable, sys.argv[1:]))
    unittest.main()
