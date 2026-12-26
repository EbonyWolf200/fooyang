#!/usr/bin/env python3
"""Report changes from the last reviewed fooyin commit, without checking out upstream code."""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request

API = "https://api.github.com/repos/fooyin/fooyin/releases/latest"
REMOTE = "https://github.com/fooyin/fooyin.git"
TAG = re.compile(r"(?:v)?[0-9]+\.[0-9]+\.[0-9]+(?:[-.][A-Za-z0-9.-]+)?")
SHA = re.compile(r"[a-f0-9]{40}")
MODULES = {
    "ReplayGain": ("src/core/engine/output/postprocessor/replaygainprocessor.cpp",),
    "Shuffle/order": ("src/core/playback/playbackorder.cpp",),
    "Title formatting": ("src/core/scripting/functions/stringfuncs.cpp",),
}
ADJACENT = ("src/core/engine", "src/core/playback", "src/core/scripting")

def published_tag():
    req = urllib.request.Request(API, headers={"Accept":"application/vnd.github+json",
                                               "User-Agent":"fooyin-mobile-release-review"})
    with urllib.request.urlopen(req, timeout=20) as response:
        item = json.loads(response.read(524288))
    tag = item.get("tag_name", "")
    if item.get("draft") or item.get("prerelease") or not isinstance(tag, str) or not TAG.fullmatch(tag):
        raise ValueError("latest release response does not contain a supported stable tag")
    return tag

def inspect(base, tag):
    env = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL="/dev/null",
               GIT_TERMINAL_PROMPT="0", GIT_ALLOW_PROTOCOL="https")
    with tempfile.TemporaryDirectory(prefix="fooyin-upstream-") as tmp:
        def git(*args):
            return subprocess.run(["git", "-c", "core.hooksPath=/dev/null", *args], cwd=tmp,
                                  env=env, check=True, timeout=100, stdout=subprocess.PIPE).stdout
        git("init", "-q", "--template=")
        git("remote", "add", "origin", REMOTE)
        git("fetch", "-q", "--no-tags", "--depth=1", "--filter=blob:none", "origin", base)
        git("update-ref", "refs/heads/mobile-base", "FETCH_HEAD^{commit}")
        git("fetch", "-q", "--no-tags", "--depth=1", "--filter=blob:none", "origin",
            f"refs/tags/{tag}:refs/tags/{tag}")
        target = git("rev-parse", f"refs/tags/{tag}^{{commit}}").decode().strip()
        changed = git("diff", "--name-status", "-z", "--no-renames", "--no-ext-diff",
                      base, target, "--", *ADJACENT)
    fields = changed.decode("utf-8", "replace").rstrip("\0").split("\0") if changed else []
    if len(fields) % 2:
        raise ValueError("unexpected git diff output")
    return target, [{"status": s, "path": p} for s, p in zip(fields[::2], fields[1::2])]

def triage(base, tag, target, changes):
    lookup = {path: module for module, paths in MODULES.items() for path in paths}
    directly = [{**c, "module": lookup[c["path"]]} for c in changes if c["path"] in lookup]
    near = [c for c in changes if c["path"] not in lookup]
    return {"checkedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
            "baselineCommit": base, "upstreamTag": tag, "upstreamCommit": target,
            "compareUrl": f"https://github.com/fooyin/fooyin/compare/{base}...{target}",
            "directPortsToReview": directly, "adjacentChanges": near,
            "disposition": ("Review direct ports and relevant adjacent differences"
                            if directly else "No direct source changes; adjacent paths are review hints only"),
            "note": "No upstream source was run, merged, or translated. This is not a compatibility decision."}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--baseline-file", type=Path,
                   default=Path(__file__).with_name("upstream-baseline.txt"))
    p.add_argument("--tag", help="Review this exact upstream release tag; default is latest stable")
    p.add_argument("--output", type=Path, default=Path("upstream-review.json"))
    args = p.parse_args()
    base = args.baseline_file.read_text().strip()
    tag = args.tag or published_tag()
    if not SHA.fullmatch(base) or not TAG.fullmatch(tag):
        p.error("baseline must be a full lowercase commit ID and tag must be a release version")
    target, changes = inspect(base, tag)
    report = triage(base, tag, target, changes)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=True) + "\n", encoding="utf-8")
    print(f"{tag} ({target}): {len(report['directPortsToReview'])} direct and "
          f"{len(report['adjacentChanges'])} adjacent changes. Review: {args.output}")

if __name__ == "__main__":
    main()
