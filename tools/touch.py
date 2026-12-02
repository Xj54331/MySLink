#!/usr/bin/env python3
"""往模拟器注入真实触摸事件（sendevent 走 /dev/input）。

为什么不用 `adb shell input tap`：`input` 每次要起一个 app_process，
两条命令之间差 2 秒，双击（系统窗口 300ms）永远触发不了，双指更是没法发。
直接写内核输入设备就能精确控制按下/移动/抬起的时序。

坐标换算：virtio 触摸屏上报 0..32767，线性映射到屏幕像素。
"""

import os
import subprocess
import sys

ADB = r"D:\andoridsdk\platform-tools\adb.exe"
SERIAL = "emulator-5554"
DEV = "/dev/input/event2"  # virtio_input_multi_touch_1（主屏）

SCREEN_W = 1080
SCREEN_H = 2340

# input-event-codes.h
EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
ABS_MT_SLOT = 0x2F
ABS_MT_POSITION_X = 0x35
ABS_MT_POSITION_Y = 0x36
ABS_MT_TRACKING_ID = 0x39
ABS_MT_PRESSURE = 0x3A
BTN_TOUCH = 0x14A
SYN_REPORT = 0


def ev(x: int, y: int) -> tuple[int, int]:
    return (
        round(x * 32767 / SCREEN_W),
        round(y * 32767 / SCREEN_H),
    )


def down_cmds(slot: int, x: int, y: int, tid: int) -> list[str]:
    gx, gy = ev(x, y)
    return [
        f"sendevent {DEV} {EV_ABS} {ABS_MT_SLOT} {slot}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_TRACKING_ID} {tid}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_POSITION_X} {gx}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_POSITION_Y} {gy}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_PRESSURE} 80",
        f"sendevent {DEV} {EV_KEY} {BTN_TOUCH} 1",
        f"sendevent {DEV} {EV_SYN} {SYN_REPORT} 0",
    ]


def move_cmds(slot: int, x: int, y: int) -> list[str]:
    gx, gy = ev(x, y)
    return [
        f"sendevent {DEV} {EV_ABS} {ABS_MT_SLOT} {slot}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_POSITION_X} {gx}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_POSITION_Y} {gy}",
        f"sendevent {DEV} {EV_SYN} {SYN_REPORT} 0",
    ]


def up_cmds(slot: int, last_slot_gets_btn_up: bool) -> list[str]:
    cmds = [
        f"sendevent {DEV} {EV_ABS} {ABS_MT_SLOT} {slot}",
        f"sendevent {DEV} {EV_ABS} {ABS_MT_TRACKING_ID} -1",
        f"sendevent {DEV} {EV_SYN} {SYN_REPORT} 0",
    ]
    if last_slot_gets_btn_up:
        cmds += [
            f"sendevent {DEV} {EV_KEY} {BTN_TOUCH} 0",
            f"sendevent {DEV} {EV_SYN} {SYN_REPORT} 0",
        ]
    return cmds


# ---------------------------------------------------------------- 二进制注入
# sendevent 每条命令要起一个进程，在模拟器上约 100ms —— 两次点击之间
# 必然超过系统的 300ms 双击窗口。改成直接往 /dev/input/eventX 写
# struct input_event 二进制，一个 cat 就能灌一整个阶段，时序可控。

import struct

_EVENT_FMT = "<qqHHi"  # timeval(sec,usec) + type(u16) + code(u16) + value(s32)


def _pair(ev_type: int, code: int, value: int) -> bytes:
    return struct.pack(_EVENT_FMT, 0, 0, ev_type, code, value)


def _syn() -> bytes:
    return _pair(EV_SYN, SYN_REPORT, 0)


def _blob_down(slot: int, x: int, y: int, tid: int) -> bytes:
    gx, gy = ev(x, y)
    return b"".join([
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_TRACKING_ID, tid),
        _pair(EV_ABS, ABS_MT_POSITION_X, gx),
        _pair(EV_ABS, ABS_MT_POSITION_Y, gy),
        _pair(EV_ABS, ABS_MT_PRESSURE, 80),
        _pair(EV_KEY, BTN_TOUCH, 1),
        _syn(),
    ])


def _blob_move(slot: int, x: int, y: int) -> bytes:
    gx, gy = ev(x, y)
    return b"".join([
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_POSITION_X, gx),
        _pair(EV_ABS, ABS_MT_POSITION_Y, gy),
        _syn(),
    ])


def _blob_up(slot: int, with_btn: bool) -> bytes:
    parts = [
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_TRACKING_ID, -1),
        _syn(),
    ]
    if with_btn:
        parts += [_pair(EV_KEY, BTN_TOUCH, 0), _syn()]
    return b"".join(parts)


def _blob_down_dev(dev: str, slot: int, x: int, y: int, tid: int) -> bytes:
    gx, gy = ev(x, y)
    return b"".join([
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_TRACKING_ID, tid),
        _pair(EV_ABS, ABS_MT_POSITION_X, gx),
        _pair(EV_ABS, ABS_MT_POSITION_Y, gy),
        _pair(EV_ABS, ABS_MT_PRESSURE, 80),
        _pair(EV_KEY, BTN_TOUCH, 1),
        _syn(),
    ])


def _blob_move_dev(dev: str, slot: int, x: int, y: int) -> bytes:
    gx, gy = ev(x, y)
    return b"".join([
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_POSITION_X, gx),
        _pair(EV_ABS, ABS_MT_POSITION_Y, gy),
        _syn(),
    ])


def _blob_up_dev(dev: str, slot: int) -> bytes:
    return b"".join([
        _pair(EV_ABS, ABS_MT_SLOT, slot),
        _pair(EV_ABS, ABS_MT_TRACKING_ID, -1),
        _syn(),
        _pair(EV_KEY, BTN_TOUCH, 0),
        _syn(),
    ])


def inject_multi(phases: list[tuple[str, bytes, float]]) -> None:
    """phases: [(设备节点, 二进制块, 等待秒数)]"""
    cmds = []
    for i, (dev, blob, wait) in enumerate(phases):
        path = f"/data/local/tmp/sonny_evt_{i}.bin"
        local = os.path.join(os.path.dirname(__file__), f"_evt_{i}.bin")
        with open(local, "wb") as f:
            f.write(blob)
        subprocess.run([ADB, "-s", SERIAL, "push", local, path],
                       check=True, stdout=subprocess.DEVNULL)
        os.remove(local)
        cmds.append(f"cat {path} > {dev}")
        if wait > 0:
            cmds.append(f"sleep {wait:.3f}")
    cmds.append("rm -f /data/local/tmp/sonny_evt_*.bin")
    subprocess.run([ADB, "-s", SERIAL, "shell", "; ".join(cmds)],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def pinch_emu(cx: int, cy: int, r1: int, r2: int, steps: int = 10, step_ms: int = 16) -> None:
    """模拟器每个手指是一台**独立**的 virtio_input_multi_touch 设备，
    所以双指必须分别往两台设备写事件，单台设备上的 slot 1 不会变成第二根手指。"""
    d0, d1 = "/dev/input/event2", "/dev/input/event4"
    phases: list[tuple[str, bytes, float]] = [
        (d0, _blob_down_dev(d0, 0, cx - r1, cy, _next_tid()), 0.02),
        (d1, _blob_down_dev(d1, 0, cx + r1, cy, _next_tid()), 0.02),
    ]
    for i in range(1, steps + 1):
        r = r1 + (r2 - r1) * i / steps
        phases.append((d0, _blob_move_dev(d0, 0, round(cx - r), cy), step_ms / 1000))
        phases.append((d1, _blob_move_dev(d1, 0, round(cx + r), cy), step_ms / 1000))
    phases.append((d0, _blob_up_dev(d0, 0), 0.01))
    phases.append((d1, _blob_up_dev(d1, 0), 0.0))
    inject_multi(phases)


def inject(phases: list[tuple[bytes, float]]) -> None:
    """phases: [(二进制块, 之后等待秒数)]，整段在一个 shell 里跑完。"""
    remote = "/data/local/tmp/sonny_evt.bin"
    cmds = []
    for i, (blob, wait) in enumerate(phases):
        path = f"/data/local/tmp/sonny_evt_{i}.bin"
        local = os.path.join(os.path.dirname(__file__), f"_evt_{i}.bin")
        with open(local, "wb") as f:
            f.write(blob)
        subprocess.run([ADB, "-s", SERIAL, "push", local, path],
                       check=True, stdout=subprocess.DEVNULL)
        os.remove(local)
        cmds.append(f"cat {path} > {DEV}")
        if wait > 0:
            cmds.append(f"sleep {wait:.3f}")
    cmds.append(f"rm -f /data/local/tmp/sonny_evt_*.bin {remote}")
    subprocess.run([ADB, "-s", SERIAL, "shell", "; ".join(cmds)],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def tap2(x: int, y: int) -> None:
    inject([(_blob_down(0, x, y, 100), 0.06), (_blob_up(0, True), 0.0)])


def double_tap2(x: int, y: int, gap_ms: int = 80) -> None:
    inject([
        (_blob_down(0, x, y, 100), 0.05),
        (_blob_up(0, True), gap_ms / 1000),
        (_blob_down(0, x, y, 101), 0.05),
        (_blob_up(0, True), 0.0),
    ])


def lift_all() -> None:
    """把手势状态清干净：两个 slot 都抬起来。避免上一条注入的指针挂在系统里。"""
    inject([(_blob_up(0, False), 0.02), (_blob_up(1, True), 0.05)])


def pinch2(cx: int, cy: int, r1: int, r2: int, steps: int = 10, step_ms: int = 16) -> None:
    phases = [
        (_blob_down(0, cx - r1, cy, 100), 0.02),
        (_blob_down(1, cx + r1, cy, 101), 0.02),
    ]
    for i in range(1, steps + 1):
        r = r1 + (r2 - r1) * i / steps
        blob = _blob_move(0, round(cx - r), cy) + _blob_move(1, round(cx + r), cy)
        phases.append((blob, step_ms / 1000))
    phases += [(_blob_up(0, False), 0.01), (_blob_up(1, True), 0.0)]
    inject(phases)


_TID = [100]


def _next_tid() -> int:
    """每次手势换一个 tracking id：同一个 id 连续复用会让系统认为还是同一根手指。"""
    _TID[0] = _TID[0] % 60000 + 1
    return _TID[0]


def drag2(x1: int, y1: int, x2: int, y2: int, steps: int = 12) -> None:
    """整段拖动写成**一个**二进制块一次灌进去。

    分多次 cat 会在事件流里插入 interrupt 边界，实测会让新手势的第一帧
    被当成「从上一帧位置瞬移过来」，产生一个巨大的假 pan。
    """
    phases = [(_blob_down(0, x1, y1, _next_tid()), 0.03)]
    for i in range(1, steps + 1):
        phases.append((
            _blob_move(0, round(x1 + (x2 - x1) * i / steps), round(y1 + (y2 - y1) * i / steps)),
            0.016,
        ))
    phases.append((_blob_up(0, True), 0.0))
    inject(phases)


def run(cmds: list[str]) -> None:
    script = ";\n".join(cmds)
    subprocess.run(
        [ADB, "-s", SERIAL, "shell", script],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def tap(x: int, y: int, hold_ms: int = 60) -> None:
    cmds = down_cmds(0, x, y, 100)
    if hold_ms:
        cmds.append(f"sleep {hold_ms / 1000:.3f}")
    cmds += up_cmds(0, True)
    run(cmds)


def double_tap(x: int, y: int, gap_ms: int = 90) -> None:
    """两次点击之间的间隔必须小于 300ms，所以整段放在一次 shell 里跑完。"""
    cmds = []
    for _ in range(2):
        cmds += down_cmds(0, x, y, 100)
        cmds.append("sleep 0.05")
        cmds += up_cmds(0, True)
        cmds.append(f"sleep {gap_ms / 1000:.3f}")
    run(cmds)


def pinch(cx: int, cy: int, r1: int, r2: int, steps: int = 12, step_ms: int = 16) -> None:
    """以 (cx,cy) 为中心的双指捏合：r1 -> r2，正值放大。"""
    cmds = down_cmds(0, cx - r1, cy, 100)
    cmds += down_cmds(1, cx + r1, cy, 101)
    for i in range(1, steps + 1):
        r = r1 + (r2 - r1) * i / steps
        cmds += move_cmds(0, round(cx - r), cy)
        cmds += move_cmds(1, round(cx + r), cy)
        cmds.append(f"sleep {step_ms / 1000:.3f}")
    cmds += up_cmds(0, False)
    cmds += up_cmds(1, True)
    run(cmds)


def drag(x1: int, y1: int, x2: int, y2: int, steps: int = 14, step_ms: int = 16) -> None:
    cmds = down_cmds(0, x1, y1, 100)
    for i in range(1, steps + 1):
        cmds += move_cmds(0, round(x1 + (x2 - x1) * i / steps), round(y1 + (y2 - y1) * i / steps))
        cmds.append(f"sleep {step_ms / 1000:.3f}")
    cmds += up_cmds(0, True)
    run(cmds)


if __name__ == "__main__":
    cmd = sys.argv[1]
    args = [int(a) for a in sys.argv[2:]]
    if cmd == "tap":
        tap2(*args)
    elif cmd == "tapx":
        tap(*args)
    elif cmd == "double2":
        double_tap2(*args)
    elif cmd == "pinch2":
        pinch2(*args)
    elif cmd == "pinch":
        pinch_emu(*args)
    elif cmd == "drag2":
        drag2(*args)
    elif cmd == "double":
        double_tap(*args)
    elif cmd == "pinch":
        pinch(*args)
    elif cmd == "drag":
        drag(*args)
    else:
        raise SystemExit(f"unknown: {cmd}")
    print(f"{cmd} {args} done")
