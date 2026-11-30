# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-11-30T11:35:54+01:00 | `0f80392818` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 46247840885) |
| [`release/0.11`](#release011) | 2026-11-30T10:45:40+01:00 | `151b817a79` | 0 | 0 | 0 | 0 | 0 | v0.11.0: none critical/high | 0 | **1 since v0.11.0**, can be released | ci-artifact (run 46245441352) |
| [`release/0.10`](#release010) | 2026-11-30T10:45:40+01:00 | `df6fcdd9ae` | 0 | 0 | 0 | 0 | 0 | v0.10.0: none critical/high | 0 | **4 since v0.10.0**, can be released | ci-artifact (run 46245456402) |

## develop

No critical or high findings on the branch head.

## release/0.11

**1 dependency update(s) merged since v0.11.0 (2026-11-26), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 1 dependency update since v0.11.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.11`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.11 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.11.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.

## release/0.10

**4 dependency update(s) merged since v0.10.0 (2026-11-20), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 4 dependency updates since v0.10.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.10`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.10 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.10.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
