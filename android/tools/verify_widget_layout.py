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
    # v2.12.45：5 條收藏行必須用 layout_height=0dp + layout_weight=1 均分卡片剩餘高度，
    # 令所有狀態嘅收藏行自動撐滿、唔再依賴 launcher 回報高度估算底部 padding。
    # 路線牌 XML 預設亦要係 56x50dp，確保 Android 12 以下同初始 preview 都係同一寬鬆比例。
    for i in range(1, 6):
        m = re.search(rf'<LinearLayout\s+android:id="@\+id/row{i}"[^>]*>', text, re.S)
        tag = m.group(0) if m else ""
        if 'android:layout_height="0dp"' not in tag or 'android:layout_weight="1"' not in tag:
            print(f"ERROR: row{i} must use layout_height=0dp + layout_weight=1", file=sys.stderr)
            return 1
        c = re.search(rf'<TextView\s+android:id="@\+id/chip{i}"[^>]*>', text, re.S)
        ctag = c.group(0) if c else ""
        if 'android:layout_width="56dp"' not in ctag or 'android:layout_height="50dp"' not in ctag:
            print(f"ERROR: chip{i} must default to 56x50dp", file=sys.stderr)
            return 1
    print("OK: all widget layout classes are RemoteViews-compatible; rows 1-5 weighted; chips 1-5 default 56x50dp")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())