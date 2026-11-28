"""Exercise the installed APK on a disposable Android 11+ emulator using adb."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET


APP = "com.schedule.assistant"
ACTIVITY = f"{APP}/.MainActivity"
BACKUPS = "/sdcard/ScheduleAssistant/backup"
LEGACY = Path(__file__).with_name("fixtures") / "backup-1.2.4.json"


class Emulator:
    def __init__(self, adb, serial):
        self.command = [adb, "-s", serial]

    def run(self, *args):
        return subprocess.check_output(self.command + list(args), text=True, timeout=15)

    def launch(self, clear=False):
        self.run("shell", "am", "force-stop", APP)
        if clear and self.run("shell", "pm", "clear", APP).strip() != "Success":
            raise AssertionError("Could not clear test app data")
        self.run("shell", "am", "start", "-W", "-n", ACTIVITY)
        self.node("calendarView")

    def node(self, resource_id, **attrs):
        for _ in range(4):
            raw = self.run("exec-out", "uiautomator", "dump", "/dev/tty")
            if "<?xml" in raw and "</hierarchy>" in raw:
                xml = raw[raw.index("<?xml"):raw.index("</hierarchy>")] + "</hierarchy>"
                root = ET.fromstring(xml)
                for node in root.iter("node"):
                    if (node.get("resource-id", "").split("/")[-1] == resource_id
                            and all(node.get(key) == value for key, value in attrs.items())):
                        return node
            time.sleep(0.2)
        raise AssertionError(f"UI control not found: {resource_id} {attrs}")

    def tap(self, resource_id):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", self.node(resource_id).get("bounds")))
        self.run("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

    def files(self):
        return set(self.run("shell", "find", BACKUPS, "-name", "*.json").splitlines())

    def pid(self):
        return self.run("shell", f"pidof {APP} || true").strip()

    def backup_page(self):
        self.tap("profileMainFragment")
        self.tap("data_management")

    def export(self, already_open=False):
        if not already_open:
            self.backup_page()
        before = self.files()
        self.tap("start_backup_button")
        for _ in range(25):
            exported = self.files() - before
            if len(exported) == 1:
                try:
                    return json.loads(self.run("shell", "cat", exported.pop()))
                except json.JSONDecodeError:
                    pass  # The file appears before Gson finishes writing it.
            time.sleep(0.2)
        raise AssertionError("No complete backup was exported")

    def restore(self, fixture, should_succeed=True):
        name = f"{BACKUPS}/backup_release_smoke.json"
        self.run("push", str(fixture), name)
        self.run("shell", "appops", "set", APP, "MANAGE_EXTERNAL_STORAGE", "allow")
        self.backup_page()
        self.tap("restore_button")
        self.tap("button1")
        if not should_succeed:
            self.node("start_backup_button", enabled="true")
            return
        try:
            self.node("data_management")
        except AssertionError as exc:
            logs = self.run("logcat", "-d", "-s", "DataBackupService")
            errors = [line for line in logs.splitlines() if "Failed to restore" in line]
            raise AssertionError(errors[-1] if errors else "Restore did not return to Profile") from exc


def check_backup(device):
    device.run("shell", "mkdir", "-p", BACKUPS)
    if device.files():
        raise AssertionError("Use an emulator without existing public backups")
    try:
        device.launch(clear=True)
        device.restore(LEGACY)
        data = device.export()
        old = json.loads(LEGACY.read_text())
        expected = {
            "a": 1, "g": old["b"], "b": old["c"], "c": old["d"], "d": old["e"],
            "e": old["f"], "f": old["g"],
        }
        assert {key: data.get(key) for key in expected} == expected, data
        assert data["h"] > 0 and data["i"], data
        for path in device.files():
            device.run("shell", "rm", path)
        with tempfile.TemporaryDirectory() as temp:
            exported = Path(temp) / "exported.json"
            exported.write_text(json.dumps(data))
            device.launch(clear=True)
            device.restore(exported)
        roundtrip = device.export()
        assert {key: roundtrip.get(key) for key in expected} == expected, roundtrip

        for path in device.files():
            device.run("shell", "rm", path)
        with tempfile.TemporaryDirectory() as temp:
            invalid = Path(temp) / "invalid.json"
            del roundtrip["d"][0]["b"]  # A shift without a date cannot be inserted.
            invalid.write_text(json.dumps(roundtrip))
            device.launch()
            device.restore(invalid, should_succeed=False)
        after_failure = device.export(already_open=True)
        assert {key: after_failure.get(key) for key in expected} == expected, after_failure
    finally:
        for path in device.files():
            device.run("shell", "rm", path)
    print("PASS: legacy backup and new export restore all six sections; invalid restore preserves data")


def wait_for_theme(device, mode, pid):
    device.run("shell", "cmd", "uimode", "night", mode)
    for _ in range(20):
        if device.pid() != pid:
            raise AssertionError(f"App exited when system night mode changed to {mode}")
        states = device.run("shell", "dumpsys", "activity", "top").split(f"ACTIVITY {ACTIVITY}")
        if len(states) > 1:
            config = next((line for line in states[-1].splitlines() if "mCurrentConfig=" in line), "")
            if config and ("-night" in config or " night " in config) == (mode == "yes"):
                device.node("calendarView")
                assert device.pid() == pid, f"App exited after switching night mode to {mode}"
                return
        time.sleep(0.2)
    raise AssertionError(f"MainActivity did not apply system night mode {mode}")


def check_theme(device):
    device.run("shell", "am", "force-stop", APP)
    device.run("shell", "cmd", "uimode", "night", "no")
    device.launch(clear=True)
    pid = device.pid()
    assert pid, "Could not identify the running app"
    try:
        for mode in ("yes", "no"):
            wait_for_theme(device, mode, pid)
    finally:
        device.run("shell", "cmd", "uimode", "night", "no")
    print("PASS: calendar remains visible and applies both system theme changes")


def check_language(device):
    device.run("shell", "am", "force-stop", APP)
    device.run("shell", "cmd", "uimode", "night", "no")
    device.launch(clear=True)
    profile = "profileMainFragment"
    system_label = device.node(profile).get("content-desc")
    language, fixed_label = ("language_english", "Profile") if system_label == "我的" else (
        "language_chinese", "我的")
    device.tap(profile)
    device.tap("app_settings")
    device.tap(language)
    device.node(profile, **{"content-desc": fixed_label})
    device.launch()
    device.node(profile, **{"content-desc": fixed_label})
    try:
        wait_for_theme(device, "yes", device.pid())
        device.node(profile, **{"content-desc": fixed_label})
    finally:
        device.run("shell", "cmd", "uimode", "night", "no")
    device.tap(profile)
    device.tap("app_settings")
    device.tap("language_system")
    device.node(profile, **{"content-desc": system_label})
    print("PASS: chosen language survives restart and a system theme change, and can follow the system again")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Disposable emulator; clears app data")
    parser.add_argument("--adb", default="adb")
    cases = {"backup": check_backup, "theme": check_theme, "language": check_language}
    parser.add_argument("case", choices=cases)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("a disposable emulator serial is required")
    cases[args.case](Emulator(args.adb, args.serial))


if __name__ == "__main__":
    main()
