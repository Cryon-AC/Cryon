# Dev log style (Discord #dev-log)

`.github/workflows/devlog.yml` runs `.github/scripts/devlog.py`:

- **Daily** at 23:00 Danish time (scheduled runs start early and wait, since GitHub starts them hours late; skipped
  within 12 hours of the last post): one post with every PR merged into `main` since the last real
  post (a manual run counts, dry runs do not; at most 48 hours back). No merges, no post.
- **Release**: when a release or pre-release is published, one post with every PR merged since the previous one. The first
  links to the download instead.
- **Manual**: *Actions → Dev log → Run workflow*. `dry_run` (on by default) prints the post in the job log instead of
  sending it.

The webhook is only read from the `DISCORD_DEVLOG_WEBHOOK` secret and is never printed. Each post pings the Dev Log
role once when the secret `DISCORD_DEVLOG_ROLE_ID` holds its ID (only that role can be mentioned).

## Layout

Every post is one Cryon-coloured embed (`#8FE0FF`, logo from `docs/assets/logo/cryon-avatar-512.png`) and always
looks like this:

```
**📋 Cryon Dev Log — Dec 20**
**🚀 Release v0.2.0**              (release posts only)

**🏢 Project**
• Short line ([#12](link))

**⚔ Combat**
• ReachA: short line ([#13](link))

**🏃 Movement**
**🧱 Other**
**🌐 1.9–1.21 clients**
```

- Sections in this order; a section without items is left out.
- Each item is `• ` + the PR title (cleaned, max 100 characters) + a link to the PR.
- Section: from the check family named in the title (before the colon, else anywhere), using the categories of the
  in-game menu (`menu/Category.CATEGORIES`): Combat → ⚔, Movement → 🏃, Lag and Player → 🧱. Titles about ViaVersion or
  1.9–1.21 clients → 🌐. Everything else → 🏢.
- CI, docs, tests and chore PRs (title prefix `CI:`, `Docs:`, `Tests:`, `Chore:`…, label `documentation`, or only
  files under `docs/`, `.github/`, tests or `*.md`) are not listed one by one: one line "N maintenance updates".

The dev log is public and always in English:

- Write PR titles in English as `<Check IDs>: <what changed>`.
- A line `Devlog: <one English sentence>` in the PR body replaces the title in the post.
- A Danish title is never posted: it becomes `<Check IDs>: detection update`, or "Internal improvements" without IDs.

## What is never posted

- Open holes: a PR labelled `security`, `vulnerability` or `hole`, or whose title or body says a hole is not fixed
  yet ("not closed", "not yet fixed", "still open", "ikke lukket" …), becomes "Security hardening (details withheld
  for now)" with no title and no link.
- Names, emails and `@mentions` are removed from titles; Discord mentions are disabled on the post.
