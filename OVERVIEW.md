# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-26T08:48:54+01:00 | `0844f4ee16` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 51805754186) |
| [`release/0.14`](#release014) | 2026-12-27T08:15:03+01:00 | `bc637e80c1` | 0 | 0 | 0 | 0 | 0 | v0.14.0: none critical/high | 0 | **1 since v0.14.0**, can be released | ci-artifact (run 52073047190) |
| [`release/0.13`](#release013) | 2026-12-27T08:15:20+01:00 | `2f52c8e791` | 0 | 0 | 0 | 0 | 0 | v0.13.0: none critical/high | 0 | **6 since v0.13.0**, can be released | ci-artifact (run 52073095574) |

## develop

No critical or high findings on the branch head.

## release/0.14

**1 dependency update(s) merged since v0.14.0 (2026-12-24), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 1 dependency update since v0.14.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.14`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.14 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.14.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.

## release/0.13

**6 dependency update(s) merged since v0.13.0 (2026-12-13), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 6 dependency updates since v0.13.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.13`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.13 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.13.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
