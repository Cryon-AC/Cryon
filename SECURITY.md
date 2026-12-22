# Security policy: bypasses and vulnerabilities

An anticheat bypass posted in a public issue helps cheat developers before it is fixed. Report these privately:

- **Bypasses:** a cheat client, module or setting that a check should catch but does not, or a way to make a check
  skip a player (a packet order, a version switch, a lag pattern).
- **Vulnerabilities:** crashes, lag or memory growth caused by packets, ways to get another player banned or set back,
  leaks of the BlinkG proxy secret, the report/upload URLs, the Discord webhook or the pseudonym key.

## How to report

Use GitHub's **private vulnerability reporting**: the
**[Report a vulnerability](https://github.com/Cryon-AC/Cryon/security/advisories/new)** button under the
repository's Security tab. Only the maintainers see the report.

Please include:

- the build or release (`/cryon version`),
- the client (version, launcher, cheat client and module with its settings),
- the server setup (Paper/Spigot 1.8.8 build, ViaVersion/ViaRewind on the server or the proxy, BungeeCord/Velocity),
- what the check did (nothing, a late flag, a flag without mitigation) and what you expected,
- a trace if you can: `/cryon report <reason>` writes a pseudonymized one to `plugins/Cryon/reports/`
  ([docs/REPORT.md](docs/REPORT.md)), `/ac trace <player>` a full one ([docs/TRACING.md](docs/TRACING.md)).

Never include IP addresses, tokens or webhook URLs.

## What happens next

- We confirm the report, usually within a few days.
- The fix gets a test that reproduces the bypass (red team, simulator or unit test), so it stays fixed.
- Until a release with the fix is out, release notes and the dev log only say "security hardening".
- We credit you in the release notes, unless you prefer not to be named.

## Supported versions

| Version | Supported |
|---|---|
| Newest release | Yes |
| Newest green build of `main` | Yes |
| Older releases and builds | No: update first and check whether the problem is still there |

## Not security issues

A legitimate player flagged by a check (a false flag) is not a vulnerability: open a public **False flag** issue with a
`/cryon report` trace instead.
