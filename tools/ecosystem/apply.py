"""Puts the shared Obsi family section into a README, and copies its pictures next to it.

    python tools/ecosystem/apply.py <README.md> --self <id> [--before "## Install"] [--assets docs/ecosystem]

  <id>       the README's own row in the table: obsitube, obsiread, obsilearn, obsitime, obsi-core,
             hours, clips, reel, spaced-writing. That row says "you are here".
  --before   where the section goes the first time, when the README has no markers yet: just above the
             first line that starts with this text. Without it, or when nothing matches, at the end.
  --assets   where the pictures go, relative to the README's folder. Default docs/ecosystem.

A README may also hold <!-- obsi-family:start --> / <!-- obsi-family:end --> near its top (put them in by hand
once): the strip of family icons between them is refreshed too.

The section is the part of docs/ecosystem/ECOSYSTEM.md between <!-- obsi-ecosystem:start --> and
<!-- obsi-ecosystem:end -->. Run it again after a change: it replaces what is between the markers in the README
and leaves everything else alone, line endings included. The pictures are copied into the repo itself, so
they show even when obsi-core cannot be seen (a private repo, a fork, offline).
"""
import glob
import json
import os
import re
import shutil
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
CORE = os.path.dirname(os.path.dirname(HERE))
KIT = os.path.join(CORE, "docs", "ecosystem")
START, END = "<!-- obsi-ecosystem:start -->", "<!-- obsi-ecosystem:end -->"
# The small strip of icons for the top of a README. Refreshed where its markers are, never added by itself.
STRIP_START, STRIP_END = "<!-- obsi-family:start -->", "<!-- obsi-family:end -->"


def ids():
    m = json.load(open(os.path.join(HERE, "members.json"), encoding="utf-8"))
    return [x["id"] for x in m["apps"] + m["plugins"]] + [m["core"]["id"]]


def section(self_id, assets, start=START, end=END):
    text = open(os.path.join(KIT, "ECOSYSTEM.md"), encoding="utf-8").read()
    a, b = text.index(start), text.index(end) + len(end)
    part = text[a:b]
    prefix = assets.strip("/").replace("\\", "/") + "/"
    part = re.sub(r'src="\./', f'src="{prefix}', part)
    # In a table row the mark joins the small line under the name; in a sentence it stays inline.
    mark = f"<!--here:{self_id}-->"
    part = "\n".join(l.replace(mark, "<br><b>you are here</b>" if l.startswith("|") else " (you are here)") for l in part.split("\n"))
    part = re.sub(r"<!--here:[a-z-]+-->", "", part)
    return part


def public(repo):
    """True, False, or None when GitHub could not be asked. Unauthenticated: a private repo answers 404."""
    try:
        urllib.request.urlopen(urllib.request.Request(f"https://api.github.com/repos/{repo}", headers={"User-Agent": "obsi-ecosystem"}), timeout=8)
        return True
    except urllib.error.HTTPError as e:
        return False if e.code == 404 else None
    except Exception:
        return None


def main():
    args = sys.argv[1:]
    if not args or args[0] in ("-h", "--help") or "--self" not in args:
        print(__doc__)
        sys.exit(0 if args and args[0] in ("-h", "--help") else 2)
    readme = os.path.abspath(args[0])
    self_id = args[args.index("--self") + 1]
    if self_id not in ids():
        sys.exit(f"Unknown --self {self_id}. One of: {', '.join(ids())}")
    before = args[args.index("--before") + 1] if "--before" in args else None
    assets = args[args.index("--assets") + 1] if "--assets" in args else "docs/ecosystem"

    with open(readme, encoding="utf-8", newline="") as f:
        old = f.read()
    nl = "\r\n" if "\r\n" in old else "\n"
    part = section(self_id, assets).replace("\r\n", "\n").replace("\n", nl)

    if START in old and END in old:
        a, b = old.index(START), old.index(END) + len(END)
        new = old[:a] + part + old[b:]
    else:
        lines = old.split(nl)
        at = next((i for i, l in enumerate(lines) if before and l.startswith(before)), None)
        if at is None:
            new = old.rstrip(nl) + nl + nl + part + nl
        else:
            new = nl.join(lines[:at]) + nl + part + nl + nl + nl.join(lines[at:])
    if STRIP_START in new and STRIP_END in new:
        strip = section(self_id, assets, STRIP_START, STRIP_END).replace("\r\n", "\n").replace("\n", nl)
        a, b = new.index(STRIP_START), new.index(STRIP_END) + len(STRIP_END)
        new = new[:a] + strip + new[b:]
    if new != old:
        with open(readme, "w", encoding="utf-8", newline="") as f:
            f.write(new)

    # The pictures, next to the README. The kit's own README needs no copy.
    dest = os.path.normpath(os.path.join(os.path.dirname(readme), assets))
    if os.path.normcase(dest) != os.path.normcase(os.path.normpath(KIT)):
        os.makedirs(os.path.join(dest, "icons"), exist_ok=True)
        shutil.copyfile(os.path.join(KIT, "banner.png"), os.path.join(dest, "banner.png"))
        for p in glob.glob(os.path.join(KIT, "icons", "*.png")):
            shutil.copyfile(p, os.path.join(dest, "icons", os.path.basename(p)))

    seen = public("Virus7976/obsi-core")
    print(("updated " if new != old else "already up to date: ") + readme)
    print("pictures in", dest, "| obsi-core is", {True: "public", False: "private", None: "unknown (offline?)"}[seen])


if __name__ == "__main__":
    main()
