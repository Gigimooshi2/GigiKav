#!/usr/bin/env python3
"""What is in Kav Beta and not in prod, worked out from the code, for the beta's home-screen widget.

    python3 tools/beta_features.py --releases releases.json --this-beta 155 > features.json

Run by the build on every beta build (.github/workflows/build.yml), from a full clone with
origin/main fetched. Nothing here is kept by hand except, in beta/feature_names.json, the readable
names and which features are recommended for prod ("ready": the widget lists those first):

  - "code": changes on the beta branch that main doesn't have (git log origin/main..HEAD). Each
    belongs to a feature: the "Feature: <name>" trailer of its commit message, else the name given
    for its id in feature_names.json, else its title cut down to a few words. Commits of one feature
    are one row. They leave the list when the beta is merged to main, or when a release takes just
    some features: their commits copied to main with "git cherry-pick -x", which notes the original.
  - "switch": features whose code is in main too but only run on the beta channel: a Kav Beta switch
    used as Beta.flag(...) in main's code, or a beta-channel-only file. They leave the list when main
    ships them (Beta.shipped, or no switch at all).

"released" is the other side of it: the features the latest prod release brought (its commits since
the release before it), except those with newer changes still on the list above.

Names are short on purpose (2-4 words). Under each the widget shows "about": what the feature does
in one short line, also kept by hand in feature_names.json (by name; a feature with none has no
second line).

"since" is the first published beta build that contains the change: the earliest beta-2.0.N release
whose commit has it as an ancestor (releases.json is GitHub's release list); a change newer than
every release gets --this-beta, the build that is running. A feature made of several commits has
"since" (its first beta) and "until" (its latest).
"""
import argparse, datetime, json, re, subprocess, sys

def git(*a, ok=False):
    r = subprocess.run(("git",) + a, capture_output=True, text=True)
    if r.returncode and not ok:
        sys.exit("git %s: %s" % (" ".join(a), r.stderr.strip()))
    return r.stdout

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--releases", required=True)
    ap.add_argument("--this-beta", type=int, default=0)
    ap.add_argument("--main", default="origin/main")
    ap.add_argument("--head", default="HEAD")
    a = ap.parse_args()
    names = json.load(open("beta/feature_names.json"))
    rel = json.load(open(a.releases))

    betas = []   # (number, sha) of published beta builds, oldest first
    for r in rel:
        m = re.fullmatch(r"beta-2\.0\.(\d+)", r.get("tag_name", ""))
        sha = r.get("target_commitish", "")
        if m and re.fullmatch(r"[0-9a-f]{40}", sha) and subprocess.run(["git", "cat-file", "-e", sha]).returncode == 0:
            betas.append((int(m.group(1)), sha))
    betas.sort()
    prod = next((r["tag_name"] for r in rel if not r.get("prerelease") and not r.get("draft") and r.get("tag_name", "").startswith("v")), "")

    def since(commit):
        for n, sha in betas:
            if subprocess.run(["git", "merge-base", "--is-ancestor", commit, sha]).returncode == 0:
                return n
        return a.this_beta or None

    def short(title):
        """A commit title with no name given: 'Kav Beta: Walking popup: the bus...' -> 'Walking popup'."""
        t = re.sub(r"^(Kav Beta|Beta)\s*:\s*", "", title)
        t = re.split(r"\s*[:(]|\s+-\s+", t)[0].strip()
        return " ".join(t.split()[:4]) or title

    fmt = "%H%x09%s%x09%(trailers:key=Feature,valueonly,separator=%x2C)"
    def commits(rng):
        for line in git("log", "--no-merges", f"--format={fmt}", rng, "--", "android", "relay").splitlines():
            sha, title, trailer = (line.split("\t") + ["", ""])[:3]
            yield sha, title, trailer
    # Commits main took one by one: main's copy -> the beta's original.
    copied = {}
    for block in git("log", "--no-merges", "--format=%x00%H%n%B", a.main).split("\0")[1:]:
        sha, _, body = block.partition("\n")
        m = re.findall(r"^\(cherry picked from commit ([0-9a-f]{40})\)$", body, re.M)
        if m:
            copied[sha] = m[-1]
    def feature(sha, title, trailer):
        sha = copied.get(sha, sha)
        return trailer.split(",")[0].strip() or next((v for k, v in names.get("commits", {}).items() if sha.startswith(k)), "") or short(title)
    def both(name):
        return {"en": name, "he": names.get("hebrew", {}).get(name, name)}

    items = []
    # 1. Only on the beta branch, gathered by feature.
    only_beta = set()
    features = {}
    for sha, title, trailer in commits(f"{a.main}..{a.head}"):
        if sha in copied.values():
            continue   # main has its copy
        only_beta.add(sha)
        name = feature(sha, title, trailer)
        n = since(sha)
        f = features.setdefault(name, {"kind": "code", "name": both(name), "betas": []})
        if n:
            f["betas"].append(n)
    for f in features.values():
        came_in = f.pop("betas")
        f["since"] = min(came_in) if came_in else None
        if came_in and max(came_in) != min(came_in):
            f["until"] = max(came_in)
        items.append(f)

    # 2. In main's code too, but only on for the beta channel.
    def src(ref):
        return git("grep", "-hE", r'const val FLAG\w* = "|Beta\.flag\(', ref, "--", "android", ok=True)
    def beta_only_switches(ref):
        text = src(ref)
        consts = dict(re.findall(r'const val (FLAG\w*) = "(\w+)"', text))
        return {consts[c] for c in re.findall(r"Beta\.flag\((\w+)\)", text) if c in consts} | set(re.findall(r'Beta\.flag\("(\w+)"\)', text))
    in_main = beta_only_switches(a.main)
    for flag in sorted(beta_only_switches(a.head)):
        first = git("log", "--reverse", "--format=%H", "-S", f'"{flag}"', a.head, "--", "android").split()
        if first and first[0] in only_beta:
            continue   # its code isn't in main at all: already listed above by its commit
        if flag not in in_main:
            continue   # main has shipped it (or dropped the switch)
        items.append({"kind": "switch", "flag": flag, "name": names["switches"].get(flag, {"en": flag, "he": flag}),
                      "since": since(first[0]) if first else None})
    for path, name in names.get("files", {}).items():
        if subprocess.run(["git", "cat-file", "-e", f"{a.main}:{path}"], capture_output=True).returncode:
            continue   # not in main: if it's on the beta branch, its commit is listed above
        first = git("log", "--reverse", "--diff-filter=A", "--format=%H", a.head, "--", path).split()
        items.append({"kind": "switch", "name": name, "since": since(first[0]) if first else None})

    # In main's code behind a beta switch, and changed again on the beta branch: one row all the same.
    rows = {}
    for i in items:
        row = rows.setdefault(i["name"]["en"], i)
        if row is not i:
            came_in = [n for r in (row, i) for n in (r.get("since"), r.get("until")) if n]
            if came_in:
                row["since"] = min(came_in)
            if came_in and max(came_in) != min(came_in):
                row["until"] = max(came_in)
    items = list(rows.values())

    # The one judgement in the list: which of these are recommended for prod (the widget's first
    # section). Kept by hand in feature_names.json, by name; anything new starts as "still in beta".
    ready = names.get("recommended", {})
    for i in items:
        i["ready"] = i["name"]["en"] in ready
        # What it does, in one short line (the widget's second line); none for a feature not described yet.
        about = names.get("about", {}).get(i["name"]["en"])
        if about:
            i["about"] = about
    items.sort(key=lambda i: (-(i.get("until") or i["since"] or 0), i["kind"], i["name"]["en"]))

    # What the latest prod release brought. No tags to compare (a shallow clone): left out.
    tags = sorted((r["tag_name"] for r in rel if not r.get("prerelease") and not r.get("draft") and re.fullmatch(r"v2\.0\.\d+", r.get("tag_name", ""))),
                  key=lambda t: int(t.rsplit(".", 1)[1]))[-2:]
    released = []
    if len(tags) == 2 and all(subprocess.run(["git", "rev-parse", "-q", "--verify", t + "^{commit}"], capture_output=True).returncode == 0 for t in tags):
        listed = {i["name"]["en"] for i in items}
        for name in dict.fromkeys(feature(*c) for c in commits(f"{tags[0]}..{tags[1]}")):
            if name in listed:
                continue
            row = {"name": both(name)}
            if names.get("about", {}).get(name):
                row["about"] = names["about"][name]
            released.append(row)
    json.dump({
        "generated": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "prod": prod, "beta": f"beta-2.0.{a.this_beta}" if a.this_beta else (f"beta-2.0.{betas[-1][0]}" if betas else ""),
        "items": items, "released": released,
    }, sys.stdout, ensure_ascii=False, indent=1)

if __name__ == "__main__":
    main()
