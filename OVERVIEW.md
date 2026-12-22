# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-22T08:56:54+01:00 | `0539fcbb28` | 0 | 0 | 0 | 0 | 0 | - | 1 | - | ci-artifact (run 50784993546) |
| [`release/0.13`](#release013) | 2026-12-22T08:43:01+01:00 | `cfd95ac446` | 0 | 0 | 0 | 0 | 0 | v0.13.0: none critical/high | 0 | **4 since v0.13.0**, can be released | ci-artifact (run 51001763319) |

## develop

No critical or high findings on the branch head.

Pipeline PRs open: [#328](https://github.com/sliceworkz/eventmodeling/pull/328) (auto-merge, CI green)

## release/0.13

**4 dependency update(s) merged since v0.13.0 (2026-12-13), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 4 dependency updates since v0.13.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.13`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.13 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.13.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
