#!/usr/bin/env python3
"""One-time hotfix: set integrity before href in the CSS CDN fallback.

Chrome checks SRI against the integrity value present when the href change
starts the request; setting href first made the fallback fetch run with the
old (fastly) hash and get blocked. Setting integrity first fixes it.
"""
import sys

OLD = ("onerror=\"this.onerror=null;this.href='https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/5.6.0/maplibre-gl.min.css';"
       "this.integrity='sha384-GriUtmHM/C5kppqM+je9BCInk5YLY4k8/MEXQNSB9gE0BLi6af+iFZlypsIX+LE6'\"")
NEW = ("onerror=\"this.onerror=null;this.integrity='sha384-GriUtmHM/C5kppqM+je9BCInk5YLY4k8/MEXQNSB9gE0BLi6af+iFZlypsIX+LE6';"
       "this.href='https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/5.6.0/maplibre-gl.min.css'\"")


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "index.html"
    s = open(path, encoding="utf-8").read()
    if NEW in s and OLD not in s:
        print("[hotfix] %s: already fixed" % path)
        return
    if s.count(OLD) != 1:
        raise SystemExit("[hotfix] pattern not found exactly once (count=%d)" % s.count(OLD))
    s = s.replace(OLD, NEW)
    open(path, "w", encoding="utf-8").write(s)
    print("[hotfix] fixed CSS fallback order in %s" % path)


if __name__ == "__main__":
    main()
