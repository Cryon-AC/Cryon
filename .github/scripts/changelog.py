#!/usr/bin/env python3
"""Writes the release notes (CHANGELOG.md) for one release: every PR merged into main since the previous tag,
grouped like the dev log (docs/DEVLOG-STYLE.md, same classification and the same public-safety rules: open holes are
withheld, emails and @mentions are dropped, maintenance PRs are counted, not listed). docs/RELEASING.md.

Environment:
  RELEASE_VERSION  version without "v", e.g. 0.2.0 (required)
  RELEASE_REF      commit or tag the release is built from (default HEAD)
  PREVIOUS_TAG     tag of the previous release (default: the newest v* tag before RELEASE_REF; none = from the start)
  CHANGELOG_OUT    output file (default CHANGELOG.md)
  GITHUB_TOKEN     read access to pull requests

PRs are found from main's first-parent history in the local clone (checkout with fetch-depth 0): squash commits end
in "(#N)", merge commits start with "Merge #N:" or "Merge pull request #N".
"""
import datetime as dt
import os
import re
import subprocess
import sys
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import devlog  # noqa: E402  (same directory)

PR_NUMBER = re.compile(r"\(#(\d+)\)\s*$|^Merge (?:pull request )?#(\d+)\b")
SECTIONS = [
    ("combat", "Combat"),
    ("movement", "Movement"),
    ("other", "Player, world and packets"),
    ("modern", "1.9+ clients"),
    ("project", "Plugin, performance and tooling"),
]


def clean(text, limit=200):
    """devlog.clean with room for 200 characters: release notes are read on GitHub, not in a Discord post."""
    text = devlog.EMAIL.sub("", text)
    text = devlog.MENTION.sub("", text)
    text = devlog.PR_REF.sub("", text)
    text = text.replace("`", "").replace("*", "").replace("_", " ").replace("|", "/")
    text = re.sub(r"\s+", " ", text).strip(" -:;,")
    return text if len(text) <= limit else text[:limit - 3].rsplit(" ", 1)[0] + "…"


devlog.clean = clean


def git(*args):
    return subprocess.check_output(("git",) + args, text=True).strip()


def previous_tag(ref):
    explicit = os.environ.get("PREVIOUS_TAG", "").strip()
    if explicit:
        return explicit
    try:
        return git("describe", "--tags", "--abbrev=0", "--match", "v*", ref + "^")
    except subprocess.CalledProcessError:
        return None


def pr_numbers(prev, ref):
    rng = "%s..%s" % (prev, ref) if prev else ref
    out = []
    for subject in git("log", "--first-parent", "--format=%s", rng).splitlines():
        m = PR_NUMBER.search(subject)
        if m:
            n = int(m.group(1) or m.group(2))
            if n not in out:
                out.append(n)
    return list(reversed(out))


def render(version, prs, prev):
    fams = devlog.families()
    groups = {k: [] for k, _ in SECTIONS}
    maint = 0
    for pr in prs:
        section, line = devlog.classify(pr, fams)
        if section is None:
            maint += 1
        elif line not in groups[section]:
            groups[section].append(line)
    lines = ["# Cryon %s" % version, "",
             "Released %s. %s." % (dt.date.today().isoformat(),
                                   "Changes since %s" % prev if prev else "First release"), "",
             "## Download", "",
             "- `Cryon-%s.jar`: the server plugin (PaperSpigot/Spigot 1.8.8, Java 8+). PacketEvents is built in." % version,
             "- `Cryon-Proxy-%s.jar`: optional, for BlinkG behind BungeeCord/Velocity." % version, "",
             "Install: drop the plugin jar into `plugins/` and restart (not `/reload`). Every check alerts and logs; "
             "automatic bans are off until you turn on `punishment.auto-ban`. See the README for the first week on a "
             "server.", "",
             "Found a false flag? Open a *False flag* issue with a `/cryon report` trace. Found a bypass? Report it "
             "privately (SECURITY.md), never in a public issue.", ""]
    for key, title in SECTIONS:
        if groups[key]:
            lines.append("## " + title)
            lines.append("")
            lines.extend("- " + l for l in groups[key])
            lines.append("")
    if maint:
        lines.append("Plus %d maintenance update%s (CI, docs, tests)." % (maint, "" if maint == 1 else "s"))
        lines.append("")
    return "\n".join(lines)


def main():
    version = os.environ["RELEASE_VERSION"].lstrip("v")
    ref = os.environ.get("RELEASE_REF", "").strip() or "HEAD"
    prev = previous_tag(ref)
    prs = []
    for n in pr_numbers(prev, ref):
        try:
            pr = devlog.gh("/repos/%s/pulls/%d" % (devlog.REPO, n))
        except urllib.error.HTTPError as e:
            print("PR #%d skipped (HTTP %d)" % (n, e.code), file=sys.stderr)
            continue
        if pr.get("merged_at"):
            prs.append(pr)
    text = render(version, prs, prev)
    out = os.environ.get("CHANGELOG_OUT", "CHANGELOG.md")
    with open(out, "w", encoding="utf-8") as f:
        f.write(text)
    print("%s: %d merged PRs since %s -> %s" % (version, len(prs), prev or "the start", out))


if __name__ == "__main__":
    main()
