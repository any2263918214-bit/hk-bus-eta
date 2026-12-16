#!/usr/bin/env python3
"""Load the one-time planner upgrade patch with the CHANGELOG entry from a plain UTF-8 file."""
import re

src = open("scripts/apply_planner_upgrade.py", encoding="utf-8").read()
src, n = re.subn(
    r"^CL_ENTRY = .*$",
    "CL_ENTRY = open('scripts/changelog_snippet.md', encoding='utf-8').read()",
    src,
    count=1,
    flags=re.M,
)
if n != 1:
    raise SystemExit("CL_ENTRY definition not found")
exec(compile(src, "apply_planner_upgrade.py", "exec"), {"__name__": "__main__"})
