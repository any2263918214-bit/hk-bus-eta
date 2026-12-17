#!/usr/bin/env python3
"""Temporary helper: apply staged Phase 3 source patch on GitHub Actions."""
import base64
import glob
import lzma
import os
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
parts = sorted(glob.glob(os.path.join(ROOT, '.github', 'ped_full_src.part.*')))
blob = b''.join(open(p, 'rb').read() for p in parts)
patch = lzma.decompress(base64.b64decode(blob))
path = '/tmp/phase3_source.patch'
open(path, 'wb').write(patch)
subprocess.run(['git', 'apply', path], cwd=ROOT, check=True)
print('phase 3 source patch applied')
