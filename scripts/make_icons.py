#!/usr/bin/env python3
"""Generate the PWA icons (512px + 192px) into a target directory.

Usage: python3 scripts/make_icons.py _site
"""
import os
import sys

from PIL import Image, ImageDraw


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "_site"
    os.makedirs(out, exist_ok=True)
    S = 512
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=96, fill=(11, 107, 89, 255))
    d.rounded_rectangle([132, 118, 380, 348], radius=34, fill=(255, 255, 255, 255))
    d.rectangle([158, 148, 354, 232], fill=(11, 107, 89, 255))
    d.rectangle([158, 250, 354, 266], fill=(11, 107, 89, 255))
    d.rectangle([251, 148, 262, 232], fill=(11, 107, 89, 255))
    d.ellipse([156, 318, 210, 372], fill=(11, 107, 89, 255))
    d.ellipse([302, 318, 356, 372], fill=(11, 107, 89, 255))
    d.ellipse([166, 328, 200, 362], fill=(255, 255, 255, 255))
    d.ellipse([312, 328, 346, 362], fill=(255, 255, 255, 255))
    img.save(os.path.join(out, "icon-512.png"))
    img.resize((192, 192), Image.LANCZOS).save(os.path.join(out, "icon-192.png"))
    print("icons written to", out)


if __name__ == "__main__":
    main()