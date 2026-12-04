# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-04T03:32:48+01:00 | `3189b22190` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 46718421512) |
| [`release/0.11`](#release011) | 2026-12-04T09:31:30+01:00 | `e4dcafc1c1` | 0 | 0 | 0 | 0 | 0 | v0.11.0: none critical/high | 0 | **2 since v0.11.0**, can be released | ci-artifact (run 46702546898) |

## develop

No critical or high findings on the branch head.

## release/0.11

**2 dependency update(s) merged since v0.11.0 (2026-11-26), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 2 dependency updates since v0.11.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.11`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.11 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.11.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
