#!/usr/bin/env python3
"""Temporary helper: apply staged Phase 2 source patch on GitHub Actions."""
import os
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
subprocess.run(['git', 'apply', os.path.join(ROOT, '.github', 'phase2_patch.diff')], cwd=ROOT, check=True)
print('phase 2 patch applied')
