# Releasing

A release is a git tag `v<major>.<minor>.<patch>` on `main`, or the same with `-beta.<n>` or `-rc.<n>` for a
pre-release. `.github/workflows/release.yml` does the rest; it never
publishes on its own.

## Steps

1. Wait until the newest **build** run on `main` is green (every job). The workflow refuses a commit without one.
2. Dry run (optional, but always before the first release and after a change to the workflow): Actions → **Release** → Run workflow, version e.g. `0.2.0`, ref `main`. The artifact
   `Cryon-0.2.0` holds the jar, `SHA256SUMS` and `CHANGELOG.md`; the run summary shows the changelog. No tag, no
   release.
3. Tag the green commit and push the tag:
   ```
   git tag -a v0.2.0 -m "Cryon 0.2.0" <sha> && git push origin v0.2.0
   ```
4. The workflow builds `Cryon-0.2.0.jar` (`RELEASE_VERSION`, shown by `/ac version` and
   in the startup log), writes the changelog and opens a **draft** release with the jar and `SHA256SUMS`. A beta or rc is marked as a pre-release.
5. Read the draft on the Releases page, edit the text if needed, and press **Publish release**.

Publishing also starts the dev log's release post on Discord (`devlog.yml`, docs/DEVLOG-STYLE.md); the tag and the
draft do not.

## Versions

- `0.x.y` until the checks have been proven on live servers. Minor (`0.3.0`): new checks or changed defaults. Patch
  (`0.2.1`): fixes only.
- `0.2.0-beta.1`, `0.2.0-rc.1`: a pre-release of `0.2.0`. The next release lists what changed since it, if it was published.
- Builds that are not releases keep `0.1.0-build<run>-<sha7>` (CI) and `0.1.0-SNAPSHOT` (local).

## Changelog

`.github/scripts/changelog.py` lists every PR merged into `main` since the previous published release (main's first-parent
history: `(#N)` or `Merge #N:`), grouped by check category with the dev log's rules (`devlog.py`): a `Devlog: <English
sentence>` line in the PR body wins over the title; maintenance PRs (CI, docs, tests) are only counted; a PR labelled
`security`/`hole` or describing an open hole becomes "Security hardening (details withheld for now)"; e-mail
addresses and @mentions are dropped. The first release has no list, only how to
install it and where to report. A PR that cannot be read stops the workflow instead of being left out.

## Security fixes

The changelog withholds what a fixed hole was. When the draft is published, the owner may describe a fix reported
through [SECURITY.md](../SECURITY.md) and credit the reporter (only if they agree) in the release text.
