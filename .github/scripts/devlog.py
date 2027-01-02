#!/usr/bin/env python3
"""Posts the Cryon dev log to Discord. Style: docs/DEVLOG-STYLE.md.

Modes:
  daily    PRs merged into main since the last real daily post (max 48 h), or DEVLOG_DATE's 22:00 UTC day.
  release  PRs merged between the previous published release and DEVLOG_TAG (an existing tag), from the
           local history, which needs every commit and tag. The first one has no list.

The webhook comes only from DISCORD_DEVLOG_WEBHOOK and is never printed. With DRY_RUN=1 the
payload is printed instead of sent; without the secret a real run fails.
"""
import datetime as dt
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

try:
    from zoneinfo import ZoneInfo
    LOCAL = ZoneInfo("Europe/Copenhagen")
except Exception:  # pragma: no cover
    LOCAL = dt.timezone.utc

REPO = os.environ.get("GITHUB_REPOSITORY", "Cryon-AC/Cryon")
API = os.environ.get("GITHUB_API_URL", "https://api.github.com")
TOKEN = os.environ.get("GITHUB_TOKEN", "")
COLOR = 0x8FE0FF
LOGO = "https://raw.githubusercontent.com/%s/main/docs/assets/logo/cryon-avatar-512.png" % REPO
CHECK_TYPE = "core/src/main/java/com/rajozost/anticheat/core/check/CheckType.java"
CHECK = "core/src/main/java/com/rajozost/anticheat/core/check/Check.java"
CATEGORY = "platform-spigot18/src/main/java/com/rajozost/anticheat/spigot/menu/Category.java"

SECTIONS = [
    ("project", "🏢 Project"),
    ("combat", "⚔ Combat"),
    ("movement", "🏃 Movement"),
    ("other", "🧱 Other"),
    ("modern", "🌐 1.9–1.21 clients"),
]
MAINT_TITLE = re.compile(r"^\s*(ci|docs?|chore|tests?|build|deps|refactor|style)\b", re.I)
MAINT_LABELS = {"documentation", "chore", "ci", "dependencies", "tests"}
MAINT_PATH = re.compile(r"^(docs/|\.github/|[^/]+\.md$|.*/src/test/|gradle/)")
SECURITY_LABELS = {"security", "vulnerability", "hole"}
OPEN_HOLE = re.compile(
    r"not (yet )?(fixed|closed|patched)|still (open|bypass)|unfixed|unpatched|open hole|"
    r"ikke (lukket|fixet|rettet)|stadig (åben|åbent)|hul(let)? er (åbent|ikke)", re.I)
MODERN = re.compile(r"viaversion|1\.(9|1[0-9]|2[0-1])\b|1\.9\+|newer clients?|nyere klient|modern client", re.I)
EMAIL = re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+")
MENTION = re.compile(r"(?<![\w`])@[\w-]+")
PR_NUMBER = re.compile(r"\(#(\d+)\)\s*$|^Merge (?:pull request )?#(\d+)\b")
PR_REF = re.compile(r"\s*\(#\d+\)\s*$")


def gh(path):
    req = urllib.request.Request(API + path, headers={
        "Accept": "application/vnd.github+json", "User-Agent": "cryon-devlog",
        **({"Authorization": "Bearer " + TOKEN} if TOKEN else {})})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def families():
    """Family name -> section, from CheckType (all families), Check (its families) and the menu's Category."""
    fams = {}
    try:
        with open(CHECK_TYPE, encoding="utf-8") as f:
            for m in re.finditer(r'^\s*[A-Z0-9_]+\("([A-Za-z0-9]+)",\s*"[A-Z0-9]+"', f.read(), re.M):
                fams[m.group(1)] = "other"
        with open(CHECK, encoding="utf-8") as f:
            parts = re.split(r"^    ([A-Z]+)\(", f.read(), flags=re.M)
        names = {parts[i]: re.findall(r'"([A-Za-z0-9]+)"', parts[i + 1]) for i in range(1, len(parts) - 1, 2)}
        with open(CATEGORY, encoding="utf-8") as f:
            cat = None
            for m in re.finditer(r'new Category\("(\w+)"|new Tile\(Check\.(\w+)', f.read()):
                if m.group(1):
                    cat = m.group(1).lower()
                    continue
                for name in names.get(m.group(2), []):
                    fams[name] = cat if cat in ("combat", "movement") else "other"
    except OSError:
        pass
    return fams


def clean(text):
    text = EMAIL.sub("", text)
    text = MENTION.sub("", text)
    text = PR_REF.sub("", text)
    text = text.replace("`", "").replace("*", "").replace("_", " ").replace("|", "/")
    text = re.sub(r"\s+", " ", text).strip(" -:;,")
    return text if len(text) <= 100 else text[:97].rsplit(" ", 1)[0] + "…"


DANISH = re.compile(r"[æøåÆØÅ]|\b(og|ikke|ved|til|med|uden|efter|eller|som|der|fra|nye?|kun|fund|rettelser|"
                    r"lukket|luk|hul(ler)?|falske|tilbage|igen|mod|over|under|hurtigere|ingen)\b", re.I)
DEVLOG_LINE = re.compile(r"^\s*devlog:\s*(.+)$", re.I | re.M)
CHECK_ID = re.compile(r"\b([A-Z][a-z]+(?:[A-Z][a-z]+)*[A-Z](?:/[A-Z])*)\b")


def english_line(title, body):
    """The post is public and in English: a 'Devlog: ...' line in the PR body wins, then an English title;
    a Danish title becomes '<check IDs>: detection update' (or a generic line without IDs)."""
    m = DEVLOG_LINE.search(body)
    if m and not DANISH.search(m.group(1)):
        return clean(m.group(1))
    if not DANISH.search(title):
        return clean(title)
    ids = []
    for word in CHECK_ID.findall(title):
        if word not in ids and not any("/" in i and i.startswith(word[:-1]) for i in ids):
            ids.append(word)
    if ids:
        return clean(", ".join(ids[:4]) + ": detection update")
    return "Internal improvements"


def is_maintenance(pr, files):
    labels = {l["name"].lower() for l in pr.get("labels", [])}
    if labels & MAINT_LABELS or MAINT_TITLE.match(pr["title"]):
        return True
    return bool(files) and all(MAINT_PATH.match(f) for f in files)


def pr_files(number):
    try:
        return [f["filename"] for f in gh("/repos/%s/pulls/%d/files?per_page=100" % (REPO, number))]
    except urllib.error.HTTPError:
        return []


def classify(pr, fams):
    """Returns (section, line) or (None, None) for maintenance."""
    labels = {l["name"].lower() for l in pr.get("labels", [])}
    title, body = pr["title"], pr.get("body") or ""
    files = pr_files(pr["number"])
    link = " ([#%d](%s))" % (pr["number"], pr["html_url"])
    if labels & SECURITY_LABELS or OPEN_HOLE.search(body) or OPEN_HOLE.search(title):
        return "other", "Security hardening (details withheld for now)"
    if is_maintenance(pr, files):
        return None, None
    line = english_line(title, body) + link
    if MODERN.search(title):
        return "modern", line
    head = title.split(":", 1)[0]
    for text in (head, title):
        sections = set()
        for word in re.findall(r"[A-Za-z][A-Za-z0-9]*", text):
            if word.lower() in ("combat", "movement"):
                sections.add(word.lower())
            fam = word if word in fams else re.sub(r"(Checks|[A-Z])$", "", word)
            if fam in fams:
                sections.add(fams[fam])
        for s in ("combat", "movement", "other"):
            if s in sections:
                return s, line
    return "project", line


def merged_between(start, end):
    out, page = [], 1
    while page <= 10:
        batch = gh("/repos/%s/pulls?state=closed&base=main&sort=updated&direction=desc&per_page=100&page=%d"
                   % (REPO, page))
        for pr in batch:
            if pr.get("merged_at"):
                at = dt.datetime.strptime(pr["merged_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)
                if start <= at < end:
                    out.append(pr)
        if len(batch) < 100 or min(
                dt.datetime.strptime(p["updated_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)
                for p in batch) < start:
            break
        page += 1
    return sorted(out, key=lambda p: p["merged_at"])


def git(*args):
    return subprocess.check_output(("git",) + args, text=True).strip()


def previous_release(tag, ref):
    """The newest published release, other than {tag}, in the history of {ref}; None for the first. A draft and a tag without a
    release do not count: nobody has read their changes. The release notes (changelog.py) start from the same one."""
    published = sorted((r for r in gh("/repos/%s/releases?per_page=100" % REPO)
                        if not r["draft"] and r["tag_name"] != tag), key=lambda r: r["published_at"], reverse=True)
    for r in published:
        name = r["tag_name"]
        if subprocess.run(["git", "merge-base", "--is-ancestor", "refs/tags/" + name, ref],
                          stderr=subprocess.DEVNULL).returncode == 0:
            return name
    return None


def pr_numbers(prev, ref):
    """The numbers in the subjects of main's first-parent history, oldest first."""
    out = []
    for subject in git("log", "--first-parent", "--format=%s", "%s..%s" % (prev, ref)).splitlines():
        m = PR_NUMBER.search(subject)
        if m:
            n = int(m.group(1) or m.group(2))
            if n not in out:
                out.append(n)
    return list(reversed(out))


def merged_prs(prev, ref):
    out = []
    for n in pr_numbers(prev, ref):
        try:
            pr = gh("/repos/%s/pulls/%d" % (REPO, n))
        except urllib.error.HTTPError as e:
            if e.code != 404:
                raise
            print("PR #%d skipped (HTTP 404)" % n, file=sys.stderr)
            continue
        if pr.get("merged_at"):
            out.append(pr)
    return out


def last_post():
    """End of the window the latest real post covered, from its devlog-posted artifact, so nothing is posted twice."""
    arts = [a for a in gh("/repos/%s/actions/artifacts?name=devlog-posted&per_page=100" % REPO)["artifacts"]
            if not a["expired"]]
    if not arts:
        return None
    run = str(max(arts, key=lambda a: a["created_at"])["workflow_run"]["id"])
    with tempfile.TemporaryDirectory() as d:
        subprocess.run(["gh", "run", "download", run, "-R", REPO, "-n", "devlog-posted", "-D", d], check=True)
        with open(os.path.join(d, "devlog-posted.txt")) as f:
            text = f.read().strip()
    if text == "posted":  # Markers from before the file held the time: the window ended as the run started.
        text = gh("/repos/%s/actions/runs/%s" % (REPO, run))["run_started_at"]
    return dt.datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)


def role_ping(env_name):
    """(content, allowed_mentions) that ping exactly the role whose ID is in env_name, or no ping when it is unset."""
    role = os.environ.get(env_name, "").strip()
    if not role.isdigit():
        return None, {"parse": []}
    return "<@&%s>" % role, {"parse": [], "roles": [role]}


def mark_posted(end):
    with open("devlog-posted.txt", "w") as f:
        f.write(end.strftime("%Y-%m-%dT%H:%M:%SZ") + "\n")


def render(prs, day, release=None):
    fams = families()
    groups = {k: [] for k, _ in SECTIONS}
    maint = 0
    for pr in prs:
        section, line = classify(pr, fams)
        if section is None:
            maint += 1
        else:
            groups[section].append(line)
    if release and not prs:
        groups["project"].append("Ready to download: [%s](https://github.com/%s/releases/tag/%s)"
                                 % (clean(release), REPO, release))
    if maint:
        groups["project"].append("%d maintenance update%s (CI, docs, tests)" % (maint, "" if maint == 1 else "s"))
    if not any(groups.values()):
        return None
    header = "**📋 Cryon Dev Log — %s %d**" % (day.strftime("%b"), day.day)
    if release:
        header += "\n**🚀 Release %s**" % clean(release)
    parts = [header]
    for key, title in SECTIONS:
        if groups[key]:
            parts.append("**%s**\n%s" % (title, "\n".join("• " + l for l in groups[key])))
    return "\n\n".join(parts)


def chunks(text, limit=4000):
    out, cur = [], ""
    for block in text.split("\n"):
        if len(cur) + len(block) + 1 > limit:
            out.append(cur.rstrip("\n"))
            cur = ""
        cur += block + "\n"
    if cur.strip():
        out.append(cur.rstrip("\n"))
    return out


def send(text, end):
    embeds = [{"description": part, "color": COLOR} for part in chunks(text)]
    embeds[-1]["footer"] = {"text": "Cryon", "icon_url": LOGO}
    # One embed per message: Discord allows 6000 characters across all embeds of a message.
    payloads = [{"username": "Cryon", "avatar_url": LOGO, "allowed_mentions": {"parse": []}, "embeds": [e]}
                for e in embeds]
    # One ping per post (the first message), only the Dev Log role.
    content, mentions = role_ping("DISCORD_DEVLOG_ROLE_ID")
    if content:
        payloads[0]["content"] = content
        payloads[0]["allowed_mentions"] = mentions
    if dry_run():
        print("[dry run] payload not sent:")
        for p in payloads:
            print(json.dumps(p, ensure_ascii=False, indent=2))
        return
    hook = os.environ.get("DISCORD_DEVLOG_WEBHOOK", "")
    for i, p in enumerate(payloads):
        if i:
            time.sleep(1)  # Below the webhook's rate limit, and the messages stay in order.
        req = urllib.request.Request(hook, data=json.dumps(p).encode("utf-8"), method="POST",
                                     headers={"Content-Type": "application/json", "User-Agent": "cryon-devlog"})
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                print("posted to Discord: HTTP %d" % r.status)
        except urllib.error.HTTPError as e:
            print("Discord rejected the post: HTTP %d" % e.code)
            sys.exit(1)
        mark_posted(end)  # From the first message on, so a later failure never repeats the whole post.


def dry_run():
    return os.environ.get("DRY_RUN", "").lower() in ("1", "true", "yes")


def main():
    if not dry_run() and not os.environ.get("DISCORD_DEVLOG_WEBHOOK", ""):
        print("DISCORD_DEVLOG_WEBHOOK is not set as a repository Actions secret; nothing sent.")
        sys.exit(1)
    mode = os.environ.get("DEVLOG_MODE", "daily")
    end = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    if mode == "release":
        tag = os.environ["DEVLOG_TAG"]
        prev = previous_release(tag, tag)
        prs = merged_prs(prev, tag) if prev else []
        print("release %s: %d merged PRs since %s" % (tag, len(prs), prev or "the start"))
        text = render(prs, dt.datetime.now(LOCAL), release=tag)
    else:
        date = os.environ.get("DEVLOG_DATE", "").strip()
        if date:
            end = dt.datetime.strptime(date, "%Y-%m-%d").replace(hour=22, tzinfo=dt.timezone.utc)
            start = end - dt.timedelta(days=1)
        else:
            last = last_post()
            if os.environ.get("DEVLOG_AUTOMATIC") and last and end - last < dt.timedelta(hours=12):
                print("::notice::Nothing posted: the last dev log went out at %s." % last.isoformat())
                return
            start = last or end - dt.timedelta(days=1)
            start = max(start, end - dt.timedelta(days=2))
        prs = merged_between(start, end)
        print("daily %s..%s: %d merged PRs" % (start.isoformat(), end.isoformat(), len(prs)))
        text = render(prs, (end - dt.timedelta(hours=6)).astimezone(LOCAL))  # After midnight: still that evening's.
    if text is None:
        print("nothing to post")
        if not dry_run() and mode != "release":
            mark_posted(end)
        return
    send(text, end)


if __name__ == "__main__":
    main()
