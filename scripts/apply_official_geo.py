#!/usr/bin/env python3
import base64, gzip, hashlib, pathlib, subprocess, sys

expected_parts = [
    '2dbd94ba1bf76d1e68e9311ee4f90ba2fb7ef0a4b8b0206216efc0bfc7aabf9f',
    '3378c00dfc6dc028e82dc8286da39ca2a6bfbf4399dbe4b98a7e534ebfab4308',
    '8e1f7d36b69923051ccb5682d320c010e5cf8ba8539071ef2e414ab8ea32f707',
    'a3b72b2d12bfae36a8df4eced5b8de96f77c81748da923f5f15c0ebc3906484c',
]
parts = []
for i in range(1, 5):
    p = pathlib.Path(f'scripts/apply_official_geo_part{i}.b64')
    s = p.read_text().strip()
    got = hashlib.sha256(s.encode()).hexdigest()
    if got != expected_parts[i - 1]:
        print(f'part {i} checksum mismatch: {got}', file=sys.stderr)
        sys.exit(1)
    parts.append(s)
b64 = ''.join(parts)
if hashlib.sha256(b64.encode()).hexdigest() != '615cc6f990f3f19dbf7b23babc8c3571158c9d6242793b95454664d6247d7b73':
    print('combined base64 checksum mismatch', file=sys.stderr)
    sys.exit(1)
raw = gzip.decompress(base64.b64decode(b64))
if hashlib.sha256(raw).hexdigest() != 'e002bbfb208e9fe013eea1915c25b2e8a8750d1af875552a2af957e6aa7971a9':
    print('patch checksum mismatch', file=sys.stderr)
    sys.exit(1)
subprocess.run(['git', 'apply', '--check', '-'], input=raw, check=True)
subprocess.run(['git', 'apply', '-'], input=raw, check=True)
print('patch applied')
