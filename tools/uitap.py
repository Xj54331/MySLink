#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按文字点击 UI（联调辅助）：uiautomator dump -> 找节点 -> input tap。

用法: python tap_text.py "连接帮助" [--index N] [--long]
"""
import re
import subprocess
import sys
import time

ADB = r"D:\andoridsdk\platform-tools\adb.exe"
SERIAL = "emulator-5554"
LOCAL = r"E:\dsh-work\SonnyLink\docs\ui.xml"


def sh(args, **kw):
    return subprocess.run([ADB, "-s", SERIAL] + args, capture_output=True, text=True, **kw)


def dump():
    sh(["shell", "uiautomator", "dump", "/sdcard/ui.xml"])
    subprocess.run(
        [ADB, "-s", SERIAL, "pull", "/sdcard/ui.xml", LOCAL],
        capture_output=True, text=True,
    )
    with open(LOCAL, encoding="utf-8") as f:
        return f.read()


def nodes(xml):
    out = []
    for m in re.finditer(r"<node[^>]*/?>", xml):
        tag = m.group(0)
        text = re.search(r'text="([^"]*)"', tag)
        desc = re.search(r'content-desc="([^"]*)"', tag)
        bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        clickable = re.search(r'clickable="(true|false)"', tag)
        if not bounds:
            continue
        label = (text.group(1) if text else "") or (desc.group(1) if desc else "")
        x1, y1, x2, y2 = map(int, bounds.groups())
        out.append({
            "label": label.strip(),
            "bounds": (x1, y1, x2, y2),
            "center": ((x1 + x2) // 2, (y1 + y2) // 2),
            "clickable": (clickable.group(1) == "true") if clickable else False,
        })
    return out


def main():
    if len(sys.argv) < 2:
        print("usage: tap_text.py <text> [index] [long]")
        return 1
    target = sys.argv[1]
    index = int(sys.argv[2]) if len(sys.argv) > 2 else 0
    long_press = len(sys.argv) > 3 and sys.argv[3] == "long"
    expect = sys.argv[4] if len(sys.argv) > 4 else None

    for attempt in range(5):
        xml = dump()
        matches = [n for n in nodes(xml) if target in n["label"] and n["bounds"][2] > n["bounds"][0]]
        if matches:
            n = matches[min(index, len(matches) - 1)]
            x, y = n["center"]
            if long_press:
                sh(["shell", "input", "swipe", str(x), str(y), str(x), str(y), "800"])
            else:
                sh(["shell", "input", "swipe", str(x), str(y), str(x), str(y), "150"])
            print(f"tap '{n['label']}' at ({x},{y})")
            if expect:
                time.sleep(1.5)
                if any(expect in m["label"] for m in nodes(dump())):
                    return 0
                print(f"  (等待 {expect} 未出现，重试)")
                continue
            return 0
        time.sleep(1.5)
    print(f"not found: {target}")
    return 2


if __name__ == "__main__":
    sys.exit(main())
