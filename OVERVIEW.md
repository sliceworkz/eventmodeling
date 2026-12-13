# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-13T18:30:19+01:00 | `9f8a06c907` | 0 | 0 | 0 | 0 | 0 | - | 1 | - | ci-artifact (run 49140124006) |
| [`release/0.13`](#release013) | 2026-12-13T18:30:04+01:00 | `f9f857e822` | 0 | 0 | 0 | 0 | 0 | v0.13.0: not scanned | 0 | none since v0.13.0 | built by this run |
| [`release/0.12`](#release012) | 2026-12-13T15:22:02+01:00 | `e30c85a638` | 0 | 0 | 0 | 0 | 0 | v0.12.0: none critical/high | 1 | **1 since v0.12.0**, can be released | ci-artifact (run 47870220058) |

## develop

No critical or high findings on the branch head.

Pipeline PRs open: [#306](https://github.com/sliceworkz/eventmodeling/pull/306) (auto-merge, CI red)

## release/0.13

No dependency updates since v0.13.0 (2026-12-13).

**Nothing to release: no changes since v0.13.0.**

- not ready: CI is still running on f9f857e822
- v0.13.0 is not scanned: what a patch would fix is not known

Automatic release: off (`release.automatic: never` in the policy).

The released v0.13.0 was not scanned: the release SBOMs could not be downloaded: release not found
.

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
