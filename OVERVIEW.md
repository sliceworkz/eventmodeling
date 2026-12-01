# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-01T19:51:23+01:00 | `3189b22190` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 46718421512) |
| [`release/0.11`](#release011) | 2026-12-01T18:24:03+01:00 | `e4dcafc1c1` | 0 | 0 | 0 | 0 | 0 | - | 0 | **2 since v0.11.0**, not ready | not scanned |
| [`release/0.10`](#release010) | 2026-12-01T18:29:30+01:00 | `1826b99fb8` | 0 | 0 | 0 | 0 | 0 | v0.10.0: none critical/high | 0 | **5 since v0.10.0**, can be released | ci-artifact (run 46702531707) |

## develop

No critical or high findings on the branch head.

## release/0.11

**2 dependency update(s) merged since v0.11.0 (2026-11-26), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Not ready to release: 2 things to settle first.**

- not ready: the branch head (e4dcafc1c1) was not scanned for vulnerabilities in the last run
- not ready: CI is red on e4dcafc1c1

Automatic release: off (`release.automatic: never` in the policy).

Not scanned in the last run: see its job summary.

## release/0.10

**5 dependency update(s) merged since v0.10.0 (2026-11-20), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 5 dependency updates since v0.10.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.10`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.10 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.10.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
