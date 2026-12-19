#!/usr/bin/env python3
"""Verify widget_home.xml only uses classes annotated @RemoteView in AOSP.

Android's RemoteViews inflater rejects any view class not annotated with
@RemoteViews.RemoteView (e.g. plain android.view.View), which makes the
launcher show "Problem loading widget" on real devices. CI has no launcher,
so this static check prevents regressions.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
LAYOUT = ROOT / "app/src/main/res/layout/widget_home.xml"

# Allowed widget layout classes (AOSP @RemoteView annotated views).
ALLOWED = {
    "AdapterViewFlipper", "FrameLayout", "GridLayout", "GridView",
    "LinearLayout", "ListView", "RelativeLayout", "StackView",
    "ViewFlipper", "ViewStub", "AnalogClock", "Button", "Chronometer",
    "ImageButton", "ImageView", "ProgressBar", "TextView", "CheckBox",
    "RadioButton", "RadioGroup", "Switch", "ToggleButton",
}

def main():
    text = LAYOUT.read_text(encoding="utf-8")
    tags = sorted(set(re.findall(r"<([A-Za-z][\w.]*)", text)))
    bad = [t for t in tags if t not in ALLOWED]
    view_count = len(re.findall(r"<[A-Za-z]", text))
    print(f"widget_home.xml views={view_count} classes={tags}")
    if bad:
        print(f"ERROR: disallowed RemoteViews classes: {bad}", file=sys.stderr)
        return 1
    if view_count > 500:
        print(f"ERROR: too many views ({view_count} > 500)", file=sys.stderr)
        return 1
    print("OK: all widget layout classes are RemoteViews-compatible")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())