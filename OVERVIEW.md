# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-24T16:33:03+01:00 | `c7f3b6e51c` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 51614484087) |
| [`release/0.14`](#release014) | 2026-12-24T16:41:57+01:00 | `89f209a653` | 0 | 0 | 0 | 0 | 0 | v0.14.0: not scanned | 0 | none since v0.14.0 | ci-artifact (run 51616089551) |
| [`release/0.13`](#release013) | 2026-12-24T08:19:54+01:00 | `33fcb3a140` | 0 | 0 | 0 | 0 | 0 | v0.13.0: none critical/high | 0 | **5 since v0.13.0**, can be released | ci-artifact (run 51273639387) |

## develop

No critical or high findings on the branch head.

## release/0.14

No dependency updates since v0.14.0 (2026-12-24).

**Nothing to release: no changes since v0.14.0.**

- v0.14.0 is not scanned: what a patch would fix is not known

Automatic release: off (`release.automatic: never` in the policy).

The released v0.14.0 was not scanned: the release SBOMs could not be downloaded: release not found
.

No critical or high findings on the branch head.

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
