"""Exercise the installed APK on a disposable Android 11+ emulator using adb."""

import argparse
from datetime import datetime, timedelta
import json
from pathlib import Path
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from zoneinfo import ZoneInfo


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

    def ui_nodes(self):
        raw = self.run("exec-out", "uiautomator", "dump", "/dev/tty")
        if "<?xml" not in raw or "</hierarchy>" not in raw:
            return ()
        xml = raw[raw.index("<?xml"):raw.index("</hierarchy>")] + "</hierarchy>"
        return ET.fromstring(xml).iter("node")

    def node(self, resource_id, **attrs):
        for _ in range(4):
            for node in self.ui_nodes():
                if (node.get("resource-id", "").split("/")[-1] == resource_id
                        and all(node.get(key) == value for key, value in attrs.items())):
                    return node
            time.sleep(0.2)
        raise AssertionError(f"UI control not found: {resource_id} {attrs}")

    def reveal(self, resource_id):
        try:
            return self.node(resource_id)
        except AssertionError:
            scroll_regions = [tuple(map(int, re.findall(r"\d+", node.get("bounds"))))
                              for node in self.ui_nodes() if node.get("scrollable") == "true"]
            if not scroll_regions:
                raise
            x1, y1, x2, y2 = max(scroll_regions, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]))
            x, height = (x1 + x2) // 2, y2 - y1
            self.run("shell", "input", "swipe", str(x), str(y1 + height * 4 // 5),
                     str(x), str(y1 + height // 5), "350")
            return self.node(resource_id)

    def tap(self, resource_id, **attrs):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", self.node(resource_id, **attrs).get("bounds")))
        self.run("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

    def files(self):
        return set(self.run("shell", "find", BACKUPS, "-name", "*.json").splitlines())

    def pid(self):
        return self.run("shell", f"pidof {APP} || true").strip()

    def reboot(self):
        boot_id_file = "/proc/sys/kernel/random/boot_id"
        previous = self.run("shell", "cat", boot_id_file).strip()
        self.run("reboot")
        deadline = time.monotonic() + 75
        while time.monotonic() < deadline:
            try:
                state = self.run("shell", f"cat {boot_id_file}; getprop sys.boot_completed").splitlines()
                if len(state) == 2 and state[0] != previous and state[1] == "1":
                    self.run("shell", "input", "keyevent", "82")
                    return
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass
            time.sleep(1)
        raise AssertionError("Emulator did not finish rebooting")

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


def check_first_schedule(device):
    device.launch(clear=True)
    device.tap("calendarDayText", text="14")
    device.tap("startScheduleButton")
    for name in ("早班", "夜班", "休息"):
        device.node("text1", text=name)
    device.tap("text1", text="夜班")
    device.node("shiftTimeText", text="20:00 - 08:00")
    device.launch()
    device.tap("calendarDayText", text="14")
    device.node("shiftTimeText", text="20:00 - 08:00")
    print("PASS: first launch can save a default shift from Home without visiting the Shift tab")


def save_date_note(device, note):
    device.tap("addNoteButton")
    device.tap("noteEditText")
    device.run("shell", "input", "text", note)
    device.run("shell", "input", "keyevent", "4")
    device.tap("confirmButton")
    device.node("shiftNoteText", text=note)


def choose_note_overwrite(device, replacement_note):
    device.node("overwrite_note_checkbox", checked="false")
    if replacement_note is not None:
        device.tap("overwrite_note_checkbox")
        device.node("replacement_note_input")
        if replacement_note:
            device.tap("replacement_note_input")
            device.run("shell", "input", "text", replacement_note)
            device.run("shell", "input", "keyevent", "4")
    device.tap("button1")


def check_home_note_overwrite(device):
    device.launch(clear=True)
    device.tap("calendarDayText", text="14")
    device.tap("startScheduleButton")
    device.tap("text1", text="夜班")
    device.node("shiftTimeText", text="20:00 - 08:00")
    save_date_note(device, "KeepThisNote")

    device.tap("startScheduleButton")
    choose_note_overwrite(device, None)
    device.tap("text1", text="早班")
    device.node("shiftTimeText", text="08:00 - 18:00")
    device.node("shiftNoteText", text="KeepThisNote")

    device.tap("startScheduleButton")
    device.tap("overwrite_note_checkbox")
    device.node("replacement_note_input")
    device.tap("button2")
    device.node("shiftTimeText", text="08:00 - 18:00")
    device.node("shiftNoteText", text="KeepThisNote")

    device.tap("startScheduleButton")
    choose_note_overwrite(device, "NewDateNote")
    device.tap("text1", text="夜班")
    device.node("shiftTimeText", text="20:00 - 08:00")
    device.node("shiftNoteText", text="NewDateNote")
    device.launch()
    device.tap("calendarDayText", text="14")
    device.node("shiftNoteText", text="NewDateNote")
    print("PASS: a manual shift change keeps the original note by default and can explicitly replace it")


def check_batch_schedule(device, replacement_note=None):
    device.run("shell", "mkdir", "-p", BACKUPS)
    if device.files():
        raise AssertionError("Use an emulator without existing public backups")
    try:
        device.launch(clear=True)
        device.run("shell", "appops", "set", APP, "MANAGE_EXTERNAL_STORAGE", "allow")
        today = datetime.fromisoformat(device.run("shell", "date", "+%Y-%m-%d").strip()).date()
        device.tap("calendarDayText", text=str(today.day))
        device.tap("startScheduleButton")
        device.tap("text1", text="夜班")
        device.node("shiftTimeText", text="20:00 - 08:00")
        save_date_note(device, "KeepThisNote")
        before = next(row for row in device.export()["d"] if row["b"] == today.isoformat())
        device.launch()

        device.tap("navigation_shift")
        device.tap("auto_schedule_fab")
        device.tap("schedule_choose_template")
        device.tap("button3")  # 编辑本次规则，首屏只展示规则摘要。
        weekday = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")[today.weekday()]
        device.reveal(f"{weekday}_spinner")
        device.tap(f"{weekday}_spinner")
        device.tap("text1", text="早班")
        device.tap("schedule_editor_save")
        for resource_id in ("start_date", "end_date"):
            device.reveal(resource_id)
            device.tap(resource_id)
            device.tap("confirm_button")
        device.tap("preview_button")
        device.reveal("preview_calendar")
        device.node("schedule_fill_only", checked="true")
        device.node("confirm_button", enabled="false")
        device.reveal("schedule_overwrite_conflicts")
        device.tap("schedule_overwrite_conflicts")
        device.tap("confirm_button")
        choose_note_overwrite(device, replacement_note)
        device.node("auto_schedule_fab")

        rows = [row for row in device.export()["d"] if row["b"] == today.isoformat()]
        assert len(rows) == 1, rows
        after = rows[0]
        assert (after["e"], after["f"]) == ("08:00", "18:00"), after
        expected_note = "KeepThisNote" if replacement_note is None else replacement_note
        assert (after["a"], after.get("g")) == (before["a"], expected_note), after
    finally:
        for path in device.files():
            device.run("shell", "rm", path)
    print(f"PASS: weekly overwrite changes the shift, retains record ID, and saves note {expected_note!r}")


def check_batch_note_overwrite(device):
    check_batch_schedule(device, "NewBatchNote")


def check_boot_alarms(device):
    device.run("shell", "mkdir", "-p", BACKUPS)
    if device.files():
        raise AssertionError("Use an emulator without existing public backups")
    tz = ZoneInfo(device.run("shell", "getprop", "persist.sys.timezone").strip() or "UTC")
    now = datetime.fromtimestamp(int(device.run("shell", "date", "+%s").strip()), tz)
    future = now + timedelta(seconds=100)
    repeat = future + timedelta(days=2)
    expired = repeat - timedelta(days=7)
    def millis(value):
        return int(value.timestamp() * 1000)

    legacy = json.loads(LEGACY.read_text())
    base = legacy["d"][0]
    legacy["d"] = [
        dict(base, a=101, b="Future once", c=millis(future), d=True),
        dict(base, a=102, b="Disabled", c=millis(future), d=False),
        dict(base, a=103, b="Missed once", c=millis(expired), d=True),
        dict(base, a=104, b="Weekly", c=millis(expired), d=True, e=True, f=1 << (repeat.isoweekday() % 7)),
    ]
    try:
        device.launch(clear=True)
        device.run("shell", "appops", "set", APP, "SCHEDULE_EXACT_ALARM", "allow")
        if int(device.run("shell", "getprop", "ro.build.version.sdk")) >= 33:
            device.run("shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
        with tempfile.TemporaryDirectory() as temp:
            fixture = Path(temp) / "alarms.json"
            fixture.write_text(json.dumps(legacy))
            device.restore(fixture)
        saved = {row["a"]: row for row in device.export()["c"]}
        assert {key for key, alarm in saved.items() if alarm["d"]} == {101, 103, 104}
        package = device.run("shell", "dumpsys", "package", APP)
        assert "stopped=false" in package and "notLaunched=false" in package
        device.run("shell", "input", "keyevent", "3")
        device.reboot()

        # Check system registrations before launching the application or opening its alarm tab.
        # sys.boot_completed can be ready well before Android delivers the last boot receivers.
        deadline = time.monotonic() + 55
        scheduled = set()
        alarm_tag = re.compile(r"^\s*tag=\*walarm\*:com\.schedule\.assistant\.ACTION_ALARM_TRIGGERED\s*$", re.M)
        while time.monotonic() < deadline:
            registrations = device.run("shell", "dumpsys", "alarm")
            logs = device.run("logcat", "-d", "-s", "AlarmScheduler")
            scheduled = set(re.findall(r"scheduleAppAlarm: alarmId=(\d+), enabled=true", logs))
            if scheduled == {"101", "104"} and len(alarm_tag.findall(registrations)) == 2:
                assert f"alarmId=101, enabled=true, time={future:%Y-%m-%d %H:%M:%S}" in logs
                assert f"alarmId=104, enabled=true, time={repeat:%Y-%m-%d %H:%M:%S}" in logs
                break
            time.sleep(1)
        else:
            raise AssertionError(f"Expected alarms 101 and 104 after boot, found {scheduled} "
                                 f"and {len(alarm_tag.findall(registrations))} pending registrations")

        # The process was started by the system and has not been opened after the reboot.
        deadline = time.monotonic() + max(0, future.timestamp() - time.time()) + 12
        while time.monotonic() < deadline:
            notifications = device.run("shell", "dumpsys", "notification")
            if any("NotificationRecord" in line and f"pkg={APP}" in line and "alarm_channel" in line
                   for line in notifications.splitlines()):
                print("Observed the restored one-shot notification before opening the app", flush=True)
                break
            time.sleep(1)
        else:
            raise AssertionError("The restored one-shot alarm did not deliver a notification")

        # Open a fresh task without force-stopping the app or triggering a second boot broadcast.
        device.run("shell", "am", "start", "-W", "-f", "0x10008000", "-n", ACTIVITY)
        device.node("calendarView")
        restored = {row["a"]: row for row in device.export()["c"]}
        assert not restored[102]["d"] and not restored[103]["d"]
        assert restored[101]["c"] == millis(future)
        assert restored[104]["d"] and restored[104]["c"] == millis(repeat)
    finally:
        for path in device.files():
            device.run("shell", "rm", path)
    print("PASS: reboot restores enabled future alarms, delivers the one-shot, and skips disabled or missed alarms")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Disposable emulator; clears app data")
    parser.add_argument("--adb", default="adb")
    cases = {"backup": check_backup, "theme": check_theme, "language": check_language,
             "first_schedule": check_first_schedule, "batch_schedule": check_batch_schedule,
             "home_note_overwrite": check_home_note_overwrite,
             "batch_note_overwrite": check_batch_note_overwrite,
             "boot_alarms": check_boot_alarms}
    parser.add_argument("case", choices=cases)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("a disposable emulator serial is required")
    cases[args.case](Emulator(args.adb, args.serial))


if __name__ == "__main__":
    main()
