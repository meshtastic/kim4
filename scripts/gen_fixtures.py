#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Write ReferenceFixtures.kt from the corpora jp-bennett/im4 generates with its Dart decoder.

    scripts/gen_fixtures.py [--all] <im4 commit> <corpus dir>...

A corpus dir holds any of documents.jsonl, raster.jsonl and text.jsonl. scripts/README.md has the
commands that make them. All of raster_extra is a 15 MB source file, so only every 25th case is kept unless
--all is given. Each case becomes, in one byte stream per kind of corpus:

    result     1 byte: 0 decoded, 1 invalid, 2 unsupported
    parameter  varuint: the profile of a raster, the bit length of a text, 0 for a document
    input      varuint length, then the bytes
    digest     4 bytes, little endian, only when decoded: ReferenceCorpusTest.kt computes the same one
"""
import base64
import itertools
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "kim4/test/org/meshtastic/kim4/ReferenceFixtures.kt"
PROFILES = [
    "mono", "master4", "master8", "master16", "master32", "master64", "grayscale16", "grayscale32", "grayscale8",
    "dynamicGlobal8", "dynamicGlobal16", "dynamicGlobal32", "dynamicGlobal64", "dynamicGlobal128",
    "dynamicGlobal256", "dynamicGlobal512", "rgb4096",
]
ALIGNS = ["left", "center", "right"]
FAMILIES = ["sans", "serif", "monospace"]
RESULTS = {"invalid": 1, "unsupported": 2}
KEEP_EVERY = {"raster_extra": 25}
LINE = 116
# A JVM string constant holds at most 65535 bytes.
LINES_PER_STRING = 500


def optional(value):
    return -1 if value is None else value


def style_ints(style):
    return [optional(style["fill"]), optional(style["stroke"]), style["strokeWidth"]]


def string_ints(text):
    units = text.encode("utf-16-le")
    return [len(units) // 2] + [units[i] | units[i + 1] << 8 for i in range(0, len(units), 2)]


def figure_ints(f):
    kind = f["type"]
    if kind == "raster":
        return [1, f["x"], f["y"]] + raster_ints(f)
    if kind == "dot":
        own = [2, *f["point"]]
    elif kind == "line":
        own = [3, *f["start"], *f["end"]]
    elif kind in ("rect", "ellipse"):
        own = [4 if kind == "rect" else 5, *f["first"], *f["second"], *f["third"]]
    elif kind == "path":
        own = [6, int(f["closed"]), len(f["points"])] + [c for p in f["points"] for c in p]
    elif kind == "wave":
        own = [7, *f["start"], *f["end"], f["depth"], int(f["closed"])]
    elif kind == "text":
        font = f.get("font") or {"family": "sans", "bold": False, "italic": False}
        own = [8, *f["origin"], optional(f["width"]), f["fontSize"], ALIGNS.index(f["align"])]
        own += [FAMILIES.index(font["family"]), int(font["bold"]), int(font["italic"])] + string_ints(f["text"])
    elif kind == "group":
        own = [9, len(f["figures"])] + [i for g in f["figures"] for i in figure_ints(g)]
    else:
        sys.exit(f"unknown figure {kind}")
    return own + style_ints(f["style"])


def raster_ints(r):
    return [r["width"], r["height"], optional(r["transparent"]), len(r["pixels"])] + r["pixels"]


def document_ints(d):
    ints = [d["width"], d["height"], PROFILES.index(d["profile"]), len(d["palette"])] + d["palette"]
    ints += [optional(d["background"])] + style_ints(d["initialStyle"]) + [len(d["figures"])]
    return ints + [i for f in d["figures"] for i in figure_ints(f)]


def digest(ints):
    h = 0x811C9DC5
    for i in ints:
        h = ((h ^ (i & 0xFFFFFFFF)) * 0x01000193) & 0xFFFFFFFF
        h ^= h >> 15
    return h


def varuint(value):
    out = bytearray()
    while value > 0x7F:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def case_bytes(kind, case):
    expected, data = case["expected"], bytes.fromhex(case["hex"])
    parameter = {"documents": 0, "raster": case.get("profile"), "text": case.get("bitLength")}[kind]
    head = varuint(parameter) + varuint(len(data)) + data
    if not expected["ok"]:
        return bytes([RESULTS[expected["kind"]]]) + head
    if kind == "documents":
        ints = document_ints(expected["document"])
    else:
        ints = raster_ints(expected) if kind == "raster" else string_ints(expected["text"])
    return b"\0" + head + digest(ints).to_bytes(4, "little")


def strings(kind, stream):
    text = base64.b64encode(stream).decode()
    lines = [text[i:i + LINE] for i in range(0, len(text), LINE)]
    parts = [lines[i:i + LINES_PER_STRING] for i in range(0, len(lines), LINES_PER_STRING)]
    names = [f"{kind.upper()}_{i}" for i in range(len(parts))]
    body = "".join(f'private const val {n} = """\n' + "\n".join(p) + '\n"""\n\n' for n, p in zip(names, parts))
    return body, names


def main():
    args = [a for a in sys.argv[1:] if a != "--all"]
    keep_every = {} if "--all" in sys.argv else KEEP_EVERY
    commit, dirs = args[0], [Path(d) for d in args[1:]]
    header = (ROOT / "config/license-header.txt").read_text().replace("$YEAR", "2026")
    out = (
        f"{header}\n// Generated by scripts/gen_fixtures.py from the corpora of jp-bennett/im4 at\n// {commit}.\n\n"
        "package org.meshtastic.kim4\n\n"
    )
    fixtures = ""
    for kind in ("documents", "raster", "text"):
        seen, stream, counts = set(), bytearray(), [0, 0, 0]
        for path in (d / f"{kind}.jsonl" for d in dirs if (d / f"{kind}.jsonl").exists()):
            with open(path) as lines:
                for line in itertools.islice(lines, 0, None, keep_every.get(path.parent.name, 1)):
                    packed = case_bytes(kind, json.loads(line))
                    if packed not in seen:
                        seen.add(packed)
                        stream += packed
                        counts[packed[0]] += 1
        body, names = strings(kind, bytes(stream))
        out += body
        fixtures += f"/** {counts[0]} decoded, {counts[1]} invalid, {counts[2]} unsupported. */\n"
        fixtures += f"internal const val {kind.upper()}_CASES: Int = {sum(counts)}\n\n"
        fixtures += f"internal val {kind.upper()}: List<String> =\n    listOf({', '.join(names)})\n\n"
        print(f"{kind}: {sum(counts)} cases ({counts[0]} decoded), {len(stream)} bytes")
    OUT.write_text(out + fixtures.rstrip("\n") + "\n")


if __name__ == "__main__":
    main()
