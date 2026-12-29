# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-29T10:03:33+01:00 | `05fa4899c2` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 52486219059) |
| [`release/0.15`](#release015) | 2026-12-29T09:09:49+01:00 | `96bc6661f1` | 0 | 0 | 0 | 0 | 0 | v0.15.0: none critical/high | 0 | **1 since v0.15.0**, can be released | ci-artifact (run 52280178160) |
| [`release/0.14`](#release014) | 2026-12-29T09:23:38+01:00 | `a24586f82f` | 0 | 0 | 0 | 0 | 0 | v0.14.0: none critical/high | 0 | **2 since v0.14.0**, can be released | ci-artifact (run 52480017708) |

## develop

No critical or high findings on the branch head.

## release/0.15

**1 dependency update(s) merged since v0.15.0 (2026-12-28), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 1 dependency update since v0.15.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.15`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.15 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.15.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.

## release/0.14

**2 dependency update(s) merged since v0.14.0 (2026-12-24), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them.

**Can be released: 2 dependency updates since v0.14.0.**

Release it with [Release 2 · Tag](https://github.com/sliceworkz/eventmodeling/actions/workflows/create-release-tag-and-bump.yaml) (*Run workflow*, branch `release/0.14`), or:

```bash
gh workflow run create-release-tag-and-bump.yaml --ref release/0.14 -R sliceworkz/eventmodeling
```

Automatic release: off (`release.automatic: never` in the policy).

No critical or high findings in the released v0.14.0 (scanned from the SBOMs attached to it).

No critical or high findings on the branch head.
