# Dependency status of sliceworkz/eventmodeling

Written by the nightly dependency pipeline after every run (sliceworkz/software-factory, `docs/dependency-updates.md`). Per branch: the vulnerabilities in what its head would ship, and the pipeline PRs waiting; per release line also its last release, scanned from the SBOMs attached to it. Every finding is in `latest/<branch>.json`, every run in `history/`.

| Branch | Last run | Head | Critical | High | Medium | Low | Blocking | Released version | Open PRs | Unreleased updates | SBOMs |
|---|---|---|---:|---:|---:|---:|---:|---|---:|---|---|
| [`develop`](#develop) | 2026-12-04T03:32:48+01:00 | `3189b22190` | 0 | 0 | 0 | 0 | 0 | - | 0 | - | ci-artifact (run 46718421512) |
| [`release/0.12`](#release012) | 2026-12-04T12:48:16+01:00 | `3189b22190` | 0 | 0 | 0 | 0 | 0 | v0.1.1: **8 blocking** | 0 | **16 since v0.1.1**, not ready | ci-artifact (run 46718421512) |
| [`release/0.11`](#release011) | 2026-12-04T09:31:30+01:00 | `e4dcafc1c1` | 0 | 0 | 0 | 0 | 0 | v0.11.0: none critical/high | 0 | **2 since v0.11.0**, can be released | ci-artifact (run 46702546898) |

## develop

No critical or high findings on the branch head.

## release/0.12

**16 dependency update(s) merged since v0.1.1 (2025-11-20), not released yet**: a patch release (*Release 2 · Tag* on this line) ships them. 371 other change(s) are unreleased too.

**Not ready to release: 1 thing to settle first.**

- not ready: CI is red on 3189b22190
- 371 other changes since v0.1.1, not dependency updates: review them before tagging

Automatic release: off (`release.automatic: never` in the policy).

Critical and high findings in the released v0.1.1 (no SBOM is attached to it: scanned from one built from the tag, not attested):

| Severity | Vulnerability | Package | Fixed in | VEX | Blocking | Since |
|---|---|---|---|---|---|---|
| High | GHSA-r7wm-3cxj-wff9 (CVE-2026-68494) | com.fasterxml.jackson.core:jackson-core 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.4 | none | yes | 2026-12-04 |
| High | GHSA-j3rv-43j4-c7qm (CVE-2026-54512) | com.fasterxml.jackson.core:jackson-databind 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.4 | none | yes | 2026-12-04 |
| High | GHSA-rmj7-2vxq-3g9f (CVE-2026-54513) | com.fasterxml.jackson.core:jackson-databind 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.4 | none | yes | 2026-12-04 |
| High | GHSA-7hhh-6rmp-j9qf (CVE-2026-89425) | com.fasterxml.jackson.core:jackson-core 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.7 | none | yes | 2026-12-04 |
| High | GHSA-cxp5-3px4-pw24 (CVE-2026-91777) | com.fasterxml.jackson.core:jackson-databind 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.7 | none | yes | 2026-12-04 |
| High | GHSA-p6pp-m3f8-5c89 (CVE-2026-89407) | com.fasterxml.jackson.core:jackson-core 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 → jackson-databind 2.20.1 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.7 | none | yes | 2026-12-04 |
| High | GHSA-q4xh-88c3-wmh7 (CVE-2026-68497) | com.fasterxml.jackson.core:jackson-databind 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.6 | none | yes | 2026-12-04 |
| High | GHSA-wv8q-qhhj-9h54 (CVE-2026-91776) | com.fasterxml.jackson.core:jackson-databind 2.20.1 (maven)<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-api 0.1.1<br>via sliceworkz-eventstore-api 0.3.3 in sliceworkz-eventmodeling-impl 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-testing 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-tests-inmem 0.1.1<br>via sliceworkz-eventstore-infra-inmem 0.3.3 in sliceworkz-eventmodeling-examples 0.1.1 | 2.21.7 | none | yes | 2026-12-04 |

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
