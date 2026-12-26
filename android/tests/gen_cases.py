#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Эталонные случаи для Java-ядра: прогоняет логику apitor_remote.py
(парсер, редактор, реверс, макрос, продолжение) и пишет cases.txt.

Пульт импортируется без Bluetooth: bleak и apitor_ble подменяются
заглушками, нужна только логика. Запуск: python3 gen_cases.py [N] > cases.txt
"""
from __future__ import annotations

import os
import random
import sys
import types

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, ROOT)


def _stub() -> None:
    """Минимальные заглушки bleak/apitor_ble: логике пульта они не нужны."""
    from enum import IntEnum
    bleak = types.ModuleType("bleak")
    bleak.BleakScanner = object
    sys.modules["bleak"] = bleak
    pkg = types.ModuleType("apitor_ble")
    pkg.__path__ = []
    proto = types.ModuleType("apitor_ble.protocol")

    class Color(IntEnum):
        OFF = 0; RED = 1; ORANGE = 2; YELLOW = 3; GREEN = 4; CYAN = 5; BLUE = 6; PURPLE = 7; WHITE = 10

    class Direction(IntEnum):
        STOP = 0; D1 = 1; D2 = 2

    class Motor(IntEnum):
        M1 = 6; M2 = 7; M3 = 8; ALL = 9; STOP_ALL = 16

    proto.Color, proto.Direction, proto.Motor = Color, Direction, Motor
    exc = types.ModuleType("apitor_ble.exceptions")
    exc.DiscoveryError = type("DiscoveryError", (Exception,), {})
    prof = types.ModuleType("apitor_ble.profiles")
    prof.drive_directions = prof.get_profile = prof.motor_from_number = None
    robot = types.ModuleType("apitor_ble.robot")
    robot.ApitorRobot = object
    sensor = types.ModuleType("apitor_ble.sensor")
    sensor.SensorFrame = object
    for name, mod in (("protocol", proto), ("exceptions", exc), ("profiles", prof),
                      ("robot", robot), ("sensor", sensor)):
        sys.modules["apitor_ble." + name] = mod
        setattr(pkg, name, mod)
    sys.modules["apitor_ble"] = pkg


_stub()
import apitor_remote as ar  # noqa: E402


def h(text: str) -> str:
    return text.encode("utf-8").hex()


def fmt_steps(steps) -> str:
    return " ".join(
        f"{s.kind}:{s.value}:{'-' if s.seconds is None else format(s.seconds, '.6f')}"
        for s in steps)


def emit(kind: str, lang: str, inp: str, exp: str) -> None:
    print(kind, lang, h(inp), h(exp))


WORDS = ["вперёд", "вперед", "назад", "влево", "вправо", "пауза", "цвет", "мигнуть",
         "forward", "back", "left", "right", "pause", "color", "blink", "wait", "flash",
         "up", "down", "rght", "ahead", "backwards", "colour", "скорость", "speed",
         "повтор", "repeat", "↑", "↓", "←", "→", "‖", "✦", "●", "»", "x", "foo", "ВПЕРЁД",
         "Forward"]
NUMS = ["1", "2", "5", "10", "99", "100", "0", "1.2с", "1.2s", "0,5сек", "3 sec", "2 секунды",
        "0.04с", "700s", "12", "13", "7", "1.25 seconds", "3s", "1.0", "x3", "×2", "-1",
        "1e3", "00", "8", "9", "123456789012345678901234567890"]


def rand_program(rnd: random.Random) -> str:
    lines = []
    for _ in range(rnd.randint(0, 8)):
        kind = rnd.random()
        if kind < 0.1:
            lines.append("# " + rnd.choice(WORDS))
        elif kind < 0.15:
            lines.append("")
        else:
            toks = []
            for _ in range(rnd.randint(1, 4)):
                toks.append(rnd.choice(WORDS))
                if rnd.random() < 0.8:
                    toks.append(rnd.choice(NUMS))
            sep = rnd.choice([" ", " · ", ", ", "; ", "  ", ""])
            line = sep.join(toks)
            if rnd.random() < 0.1:
                line += "  # комментарий"
            lines.append(line)
    nl = rnd.choice(["\n", "\r\n", "\n", "\r"])
    return nl.join(lines) + (nl if rnd.random() < 0.5 else "")


def parse_case(rnd, lang):
    text = rand_program(rnd)
    max_steps = rnd.choice([0, 0, 0, 3])
    steps, repeat, speed, errors = ar.parse_program(text, max_steps)
    exp = f"{fmt_steps(steps)}|{repeat}|{speed}|" + "\n".join(errors)
    emit("parse", lang, f"{max_steps}\n{text}", exp)


EDITOR_KEYS = (["w", "a", "s", "d", "up", "down", "left", "right", " ", "b", "c", "]", "[", "+",
                "-", "=", "_", "*", "backspace"] + list("0123456789") * 2 + ["esc", "enter", "f",
                                                                              "g", "z"])


def editor_case(rnd, lang):
    max_steps = rnd.choice([0, 0, 4])
    ed_speed0 = rnd.randint(1, 12)
    ed = ar.ProgramEditor(max_steps=max_steps, speed=ed_speed0)
    now = 100.0
    keys, outs = [], []
    for _ in range(rnd.randint(1, 30)):
        now = float(f"{now + rnd.choice([0.1, 0.3, 0.5, 0.9, 1.2, 1.6, 3.0]):.1f}")
        key = rnd.choice(EDITOR_KEYS)
        keys.append(f"{now:.1f}={key}")
        res = ed.key(key, now)
        outs.append("None" if res is None else f"{res.action}~{res.text}")
    outs.append(ed.line())
    outs.append(ed.serialize())
    outs.append(format(ed.estimate(), ".6f"))
    emit("editor", lang, f"{max_steps}|{ed_speed0}|" + "\t".join(keys), "\n".join(outs))


def editor_from(text, rnd):
    steps, repeat, speed, errors = ar.parse_program(text, 0)
    ed = ar.ProgramEditor(speed=rnd.randint(1, 12))
    ed.set_program(steps, repeat, speed)
    return ed


def good_program(rnd) -> str:
    parts = []
    for _ in range(rnd.randint(1, 9)):
        k = rnd.choice(["вперёд", "назад", "влево", "вправо", "пауза", "мигнуть", "цвет", "скорость"])
        if k == "цвет":
            parts.append(f"цвет {rnd.randint(0, 8)}")
        elif k == "скорость":
            parts.append(f"скорость {rnd.randint(1, 12)}")
        elif rnd.random() < 0.5 and k != "мигнуть":
            parts.append(f"{k} {rnd.choice(['0.4', '1.2', '0.05', '2.345', '0.1'])}с")
        else:
            parts.append(f"{k} {rnd.randint(1, 5)}")
    head = rnd.choice(["", "скорость 9\n", "повтор 3\n", "speed 2\nrepeat 2\n"])
    return head + "\n".join(parts) + "\n"


def reverse_case(rnd, lang):
    text = good_program(rnd)
    ed = editor_from(text, rnd)
    mode = rnd.choice(["back", "front"])
    drop = rnd.random() < 0.5
    base = rnd.choice([None, 0, 3, 8])
    res = ar.reversed_steps(ed, mode, drop_pauses=drop, base_light=base)
    emit("reverse", lang, f"{ed.speed}|{mode}|{int(drop)}|{base}|{text}", fmt_steps(res))
    # частичный реверс и продолжение
    n = len(ed.steps)
    idx = rnd.randint(0, n)
    done = ed.steps[:idx]
    current = ed.steps[idx] if idx < n and rnd.random() < 0.7 else None
    used = rnd.choice([0.0, 0.03, 0.2, 0.7, 1.5, 9.0])
    res = ar.partial_reverse_steps(done, ed, mode, current=current, used=used,
                                   drop_pauses=drop, base_light=base)
    emit("partial", lang, f"{ed.speed}|{mode}|{int(drop)}|{base}|{idx}|{int(current is not None)}|{used}|{text}",
         fmt_steps(res))
    rep = rnd.randint(1, max(1, ed.repeat))
    info = ar.ResumeInfo(ed.steps, idx, used, ed, "editor", speed=ed.speed, led=base,
                         repeat=ed.repeat, rep=rep)
    emit("resume", lang, f"{ed.speed}|{idx}|{used}|{rep}|{text}",
         fmt_steps(info.remaining()) + "|" + fmt_steps(info.remaining_all()) + "|"
         + fmt_steps(ar.merge_moves(info.remaining_all())))


def macro_case(rnd, lang):
    m = ar.MacroRecorder()
    sp = rnd.randint(1, 12)
    sp0 = sp
    m.start(sp)
    now = 50.0
    ops = []
    for _ in range(rnd.randint(1, 15)):
        now = float(f"{now + rnd.choice([0.01, 0.04, 0.06, 0.09, 0.2, 0.5, 1.3333, 2.0]):.4f}")
        r = rnd.random()
        if r < 0.5:
            kind = rnd.choice(["fwd", "back", "left", "right", None])
            sp2 = rnd.choice([sp, sp, rnd.randint(1, 12)])
            ops.append(f"move,{kind},{now:.4f},{sp2}")
            m.move(kind, now, sp2)
        elif r < 0.75:
            kind = rnd.choice(["color", "blink"])
            val = rnd.randint(0, 8) if kind == "color" else 1
            ops.append(f"event,{kind},{val},{now:.4f}")
            m.event(kind, val, now)
        else:
            sp = rnd.randint(1, 12)
            ops.append(f"speed,{sp},{now:.4f}")
            m.speed_changed(sp, now)
    now = float(f"{now + rnd.choice([0.0, 0.5]):.4f}")
    ops.append(f"stop,{now:.4f}")
    steps = m.stop(now)
    emit("macro", lang, f"{sp0}|" + ";".join(ops), fmt_steps(steps))


if __name__ == "__main__":
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 400
    rnd = random.Random(20261226)
    for i in range(n):
        lang = "en" if i % 3 == 0 else "ru"
        ar.LANG = lang
        parse_case(rnd, lang)
        editor_case(rnd, lang)
        reverse_case(rnd, lang)
        macro_case(rnd, lang)
