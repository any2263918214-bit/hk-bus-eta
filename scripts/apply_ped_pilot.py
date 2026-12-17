#!/usr/bin/env python3
"""Temporary helper: unpack staged pilot source payload on GitHub Actions."""
import base64
import os
import shutil
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PDIR = os.path.join(ROOT, '.github', 'ped_payload')
parts = sorted(f for f in os.listdir(PDIR) if f.startswith('part.'))
blob = b''.join(open(os.path.join(PDIR, f), 'rb').read() for f in parts)
raw = base64.b64decode(blob)
subprocess.run(['tar', '-xJf', '-', '-C', ROOT], input=raw, check=True)
# GITHUB_TOKEN cannot push workflow-file edits; pages.yml is pushed separately via MCP.
subprocess.run(['git', 'checkout', '--', '.github/workflows/pages.yml'], cwd=ROOT, check=True)
entry_path = os.path.join(ROOT, 'scripts', 'changelog_pilot_entry.md')
if os.path.exists(entry_path):
    entry = open(entry_path, encoding='utf-8').read()
    cp = os.path.join(ROOT, 'CHANGELOG.md')
    s = open(cp, encoding='utf-8').read()
    if '方案 2 Phase 1' not in s:
        s = s.replace('# 更新記錄\n\n', '# 更新記錄\n\n' + entry, 1)
        open(cp, 'w', encoding='utf-8').write(s)
    os.remove(entry_path)
shutil.rmtree(PDIR, ignore_errors=True)
print('pilot source applied')
