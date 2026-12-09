#!/usr/bin/env python3
"""Drive the debug APK on a running emulator and screenshot each Horus cockpit tab.

Used by .github/workflows/cockpit-emulator.yml. Taps by on-screen text found in a
uiautomator dump, so it does not depend on pixel positions. It never presses the
final Upload button: the Upload tab is shot with its confirm dialog open, then cancelled.
"""
import base64
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "dev.lattice.edge"
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "cockpit-screenshots")
OUT.mkdir(parents=True, exist_ok=True)
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True).stdout


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/ui.xml", check=False)
    try:
        root = ET.fromstring(xml[xml.find("<?xml"):] if "<?xml" in xml else xml)
    except ET.ParseError:
        return []
    out = []
    for n in root.iter("node"):
        m = BOUNDS.match(n.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            out.append({"text": n.get("text", ""), "desc": n.get("content-desc", ""),
                        "cls": n.get("class", ""), "x": (x1 + x2) // 2, "y": (y1 + y2) // 2})
    return out


def dismiss_system_dialogs(ns=None):
    """A cold CI emulator often shows "<app> isn't responding" for the launcher; answer Wait."""
    ns = nodes() if ns is None else ns
    if any("isn't responding" in n["text"] for n in ns):
        wait = [n for n in ns if n["text"] == "Wait"]
        if wait:
            adb("shell", "input", "tap", str(wait[0]["x"]), str(wait[0]["y"]))
            time.sleep(1.5)
            return True
    return False


def find(label, last=False):
    ns = nodes()
    if dismiss_system_dialogs(ns):
        ns = nodes()
    hits = [n for n in ns if label in (n["text"], n["desc"])]
    if not hits:
        return None
    return sorted(hits, key=lambda n: n["y"])[-1 if last else 0]


def tap(label, last=False, tries=5):
    for _ in range(tries):
        n = find(label, last)
        if n:
            adb("shell", "input", "tap", str(n["x"]), str(n["y"]))
            time.sleep(1.5)
            return True
        time.sleep(2)
    print(f"::warning::could not find '{label}' on screen")
    dump_texts(f"missing {label}")
    return False


def scroll_to(label, swipes=20):
    for _ in range(swipes):
        if find(label):
            return True
        adb("shell", "input", "swipe", "540", "1700", "540", "700", "400")
        time.sleep(0.8)
    return False


def shot(name):
    dismiss_system_dialogs()
    png = OUT / f"{name}.png"
    with open(png, "wb") as fh:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], check=True, stdout=fh)
    print(f"saved {png}")
    # The artifact store can be out of reach for a reader; the log always is.
    data = base64.b64encode(png.read_bytes()).decode("ascii")
    print(f"::group::PNG {name}")
    print(f"BEGIN-PNG {name}")
    for i in range(0, len(data), 4000):
        print(data[i:i + 4000])
    print(f"END-PNG {name}")
    print("::endgroup::")


def dump_texts(why):
    print(f"::group::on-screen text ({why})")
    for n in nodes():
        if n["text"] or n["desc"]:
            print(f'{n["y"]:5d} {n["x"]:5d} {n["cls"]} text={n["text"]!r} desc={n["desc"]!r}')
    print("::endgroup::")


def type_into(index, text):
    fields = [n for n in nodes() if n["cls"] == "android.widget.EditText"]
    if len(fields) <= index:
        print(f"::warning::text field {index} not found")
        return
    f = fields[index]
    adb("shell", "input", "tap", str(f["x"]), str(f["y"]))
    time.sleep(0.8)
    adb("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(0.8)
    adb("shell", "input", "keyevent", "111")  # ESC: hide the keyboard without leaving the screen
    time.sleep(0.8)


def main():
    adb("shell", "settings", "put", "global", "window_animation_scale", "0")
    adb("shell", "settings", "put", "global", "transition_animation_scale", "0")
    adb("shell", "settings", "put", "global", "animator_duration_scale", "0")
    time.sleep(20)  # let the launcher settle so it does not raise an ANR over the app
    dismiss_system_dialogs()
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/.ui.MainActivity")
    time.sleep(8)
    shot("00-launch")
    tap("Settings", last=True)
    if not scroll_to("Horus cockpit"):
        shot("99-settings-no-cockpit")
        sys.exit("Horus cockpit row not found in Settings")
    shot("01-settings-entry")
    tap("Horus cockpit")
    time.sleep(10)  # first beacon read hits horus.pathofphi.com
    shot("02-telemetry")

    tap("Upload")
    type_into(0, "edge-ci")
    type_into(1, "emulator")
    shot("03-upload")
    if tap("Sign and upload…"):
        shot("04-upload-confirm")
        tap("Cancel")

    tap("Sign")
    type_into(0, "Truth in Light from the emulator")
    tap("Sign", last=True)
    time.sleep(2)
    shot("05-sign")

    tap("Skills")
    tap("Check for updates")
    time.sleep(6)
    shot("06-skills")
    if tap("Install"):  # local only: download, check sha256 against the URL, store
        time.sleep(8)
        shot("06b-skills-installed")

    row = find("Skills")
    if row:  # the tab row scrolls; bring "Key" into view
        adb("shell", "input", "swipe", "900", str(row["y"]), "150", str(row["y"]), "300")
        time.sleep(1)
    tap("Key")
    time.sleep(2)
    shot("07-key")


if __name__ == "__main__":
    main()
