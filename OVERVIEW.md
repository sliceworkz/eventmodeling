# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-23T08:50:30+01:00 | `84c5150007` | 0 | 0 | 0 | 0 | 0 | - | 1 | - | ci-artifact (run 51179225037) |
| [`release/0.13`](#release013) | 2026-12-23T08:19:34+01:00 | `33fcb3a140` | 0 | 0 | 0 | 0 | 0 | v0.13.0: none critical/high | 0 | **5 since v0.13.0**, can be released | ci-artifact (run 51273639387) |

## develop

No critical or high findings on the branch head.

Pipeline PRs open: [#332](https://github.com/sliceworkz/eventmodeling/pull/332) (auto-merge, CI green)

## release/0.13

**5 dependency update(s) merged since v0.13.0 (2026-12-13), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 5 dependency updates since v0.13.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.13`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.13 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.13.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
