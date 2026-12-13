# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-13T16:00:45+01:00 | `4523eb2bd7` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 48955054721) |
| [`release/0.12`](#release012) | 2026-12-13T15:22:02+01:00 | `e30c85a638` | 0 | 0 | 0 | 0 | 0 | v0.12.0: none critical/high | 1 | **1 since v0.12.0**, can be released | ci-artifact (run 47870220058) |

## develop

No critical or high findings on the branch head.

## release/0.12

**1 dependency update(s) merged since v0.12.0 (2026-12-04), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 1 dependency update since v0.12.0.**

- pipeline PR #304 has red CI: its updates are not in this release

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.12`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.12 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.12.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.

Pipeline PRs open: [#304](https://github.com/sliceworkz/eventmodeling/pull/304) (auto-merge, CI red)
