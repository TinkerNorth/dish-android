#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Writes the fuzz corpus, kept as commented hex, as the bytes a libFuzzer target reads.

write_seeds.py <corpus directory> <output directory>
"""

import pathlib
import sys


def seed_of(text: str) -> bytes:
    return bytes.fromhex("".join(line.split("#")[0] for line in text.splitlines()))


def main() -> None:
    corpus, out = (pathlib.Path(argument) for argument in sys.argv[1:])
    for source in sorted(corpus.glob("*/*.hex")):
        seed = out / source.parent.name / source.stem
        seed.parent.mkdir(parents=True, exist_ok=True)
        seed.write_bytes(seed_of(source.read_text(encoding="utf-8")))


if __name__ == "__main__":
    main()
