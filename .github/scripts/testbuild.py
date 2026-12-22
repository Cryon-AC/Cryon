#!/usr/bin/env python3
"""Posts a green main build to the Discord test-builds channel, with the jars attached.

Input (from .github/workflows/testbuild.yml): the jars in BUILD_DIR, BUILD_NUMBER, BUILD_SHA, RUN_URL.
Tester ping (DISCORD_TESTER_ROLE_ID, PING=auto|always|never): auto pings unless POSTED_RECENTLY is set. A sent post
leaves testbuild-posted.txt (the build's run id), which the workflow keeps as artifact testbuild-posted.
The webhook comes only from DISCORD_TESTBUILD_WEBHOOK and is never printed. With DRY_RUN=1 the payload is
printed instead of sent. Without the secret the job skips with a notice, so forks and unset repos stay green.
"""
import glob
import json
import os
import sys
import urllib.error
import urllib.request
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from devlog import COLOR, LOGO, dry_run, role_ping  # noqa: E402

# Discord's attachment limit for webhooks without a boosted server; above it the post links to the run instead.
MAX_FILES_BYTES = 9 * 1024 * 1024


def jars(build_dir):
    files = sorted(glob.glob(os.path.join(build_dir, "**", "*.jar"), recursive=True))
    return [f for f in files if not f.endswith(("-sources.jar", "-javadoc.jar"))]


def payload(files):
    number = os.environ["BUILD_NUMBER"]
    sha = os.environ["BUILD_SHA"][:7]
    run = os.environ["RUN_URL"]
    lines = ["The newest build of main. What changed is in the dev log.", "",
             "All tests passed. Commit `%s` · [build log](%s)" % (sha, run)]
    if files:
        lines.append("Server: `%s`" % next((os.path.basename(f) for f in files if "Proxy" not in f), "?"))
        proxy = [os.path.basename(f) for f in files if "Proxy" in f]
        if proxy:
            lines.append("Proxy (BungeeCord/Velocity): `%s`" % proxy[0])
    else:
        lines.append("The jars are too large for Discord: download them from the build log (Artifacts).")
    embed = {"title": "Test build #%s" % number, "url": run, "description": "\n".join(lines), "color": COLOR,
             "footer": {"text": "Cryon · PacketEvents built in, one jar", "icon_url": LOGO}}
    return {"username": "Cryon", "avatar_url": LOGO, "allowed_mentions": {"parse": []}, "embeds": [embed]}


def should_ping():
    mode = os.environ.get("PING", "auto").strip().lower()
    if mode == "never":
        return False
    if mode == "always":
        return True
    return not os.environ.get("POSTED_RECENTLY")


def multipart(body, files):
    boundary = uuid.uuid4().hex
    parts = [b"--" + boundary.encode(), b'Content-Disposition: form-data; name="payload_json"',
             b"Content-Type: application/json", b"", json.dumps(body).encode("utf-8")]
    for i, path in enumerate(files):
        with open(path, "rb") as f:
            data = f.read()
        parts += [b"--" + boundary.encode(),
                  ('Content-Disposition: form-data; name="files[%d]"; filename="%s"'
                   % (i, os.path.basename(path))).encode("utf-8"),
                  b"Content-Type: application/java-archive", b"", data]
    parts += [b"--" + boundary.encode() + b"--", b""]
    return b"\r\n".join(parts), "multipart/form-data; boundary=" + boundary


def main():
    hook = os.environ.get("DISCORD_TESTBUILD_WEBHOOK", "")
    if not dry_run() and not hook:
        print("::notice::DISCORD_TESTBUILD_WEBHOOK is not set as a repository Actions secret; nothing sent.")
        return
    files = jars(os.environ.get("BUILD_DIR", "build-artifact"))
    if not files:
        print("no jars found in the build artifact")
        sys.exit(1)
    if sum(os.path.getsize(f) for f in files) > MAX_FILES_BYTES:
        files = []
    body = payload(files)
    ping = should_ping()
    content, mentions = role_ping("DISCORD_TESTER_ROLE_ID") if ping else (None, {"parse": []})
    if content:
        body["content"] = content
        body["allowed_mentions"] = mentions
    print("tester ping: %s" % ("yes" if content else "no"))
    if dry_run():
        print("[dry run] payload not sent, files: %s" % [os.path.basename(f) for f in files])
        print(json.dumps(body, ensure_ascii=False, indent=2))
        return
    data, content_type = multipart(body, files)
    req = urllib.request.Request(hook, data=data, method="POST",
                                 headers={"Content-Type": content_type, "User-Agent": "cryon-testbuild"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            print("posted to Discord: HTTP %d" % r.status)
        with open("testbuild-posted.txt", "w") as f:
            f.write(os.environ["RUN_URL"].rstrip("/").rsplit("/", 1)[-1] + "\n")
        with open(os.environ.get("GITHUB_OUTPUT", os.devnull), "a") as f:
            f.write("posted=1\n")
    except urllib.error.HTTPError as e:
        print("Discord rejected the post: HTTP %d" % e.code)
        sys.exit(1)


if __name__ == "__main__":
    main()
