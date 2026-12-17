#!/usr/bin/env python3
"""Generate the PWA icons (512px + 192px) from the selected app icon master.

Usage: python3 scripts/make_icons.py _site
"""
import os
import sys
from pathlib import Path

from PIL import Image


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "_site"
    os.makedirs(out, exist_ok=True)
    master_path = Path(__file__).resolve().parent.parent / "app-icon.png"
    img = Image.open(master_path).convert("RGBA")
    if img.size != (512, 512):
        img = img.resize((512, 512), Image.LANCZOS)
    img.save(os.path.join(out, "icon-512.png"), optimize=True)
    img.resize((192, 192), Image.LANCZOS).save(os.path.join(out, "icon-192.png"), optimize=True)

    # Maskable icon: flat brand-blue canvas with the whole artwork scaled to 75%
    # and centred, keeping every piece inside the 80% safe-zone circle required
    # by Android adaptive / PWA masks.  (Standard icon keeps its original crop.)
    bg_rgb = img.getpixel((256, 2))[:3]
    canvas = Image.new("RGB", (512, 512), bg_rgb)
    inner = img.resize((384, 384), Image.LANCZOS)
    canvas.paste(inner, (64, 64), inner)
    canvas.save(os.path.join(out, "icon-maskable-512.png"), optimize=True)
    canvas.resize((192, 192), Image.LANCZOS).save(os.path.join(out, "icon-maskable-192.png"), optimize=True)
    print("icons written to", out)


if __name__ == "__main__":
    main()
