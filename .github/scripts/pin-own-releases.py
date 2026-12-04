#!/usr/bin/env python3
"""Pin our own -SNAPSHOT dependencies to their newest release, on a release branch just cut from develop.

A property of the root pom named like sliceworkz.<name>.version whose value ends in -SNAPSHOT is set to the highest
release of the artifacts that name it as their version, wherever in the reactor they do. The releases are read from
the repositories the root pom declares, plus Maven Central, with the credentials of settings.xml for a repository
that has a <server> of the same id: so a library on Central (the eventstore) and one on the cloudrepo (plugins,
dashboard) are looked up alike, and the script names no repository itself.

The pom is edited as text, so nothing else in it changes. Prints one line per property changed; exits non-zero,
having changed nothing, when one has no release at all. Plain Python 3, standard library only.

    pin-own-releases.py [--dry-run] [--settings ~/.m2/settings.xml] [project dir]
"""
import argparse
import base64
import os
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

CENTRAL = ("central", "https://repo.maven.apache.org/maven2")
OWN_PROPERTY = re.compile(r"^sliceworkz\.[\w.-]+\.version$")
# what is not a release: the same qualifiers the pom's versions-maven-plugin ruleSet ignores
NOT_A_RELEASE = re.compile(r"(?i)(-SNAPSHOT$|-M\d+$|-(alpha|beta)|-rc[-.]?\d+)")


def local(tag):
    return tag.rsplit("}", 1)[-1]


def children(element, name):
    return [c for c in element if local(c.tag) == name]


def child_text(element, name):
    found = children(element, name)
    return found[0].text.strip() if found and found[0].text else None


def own_snapshot_properties(root_pom):
    properties = next((p for p in root_pom.getroot() if local(p.tag) == "properties"), None)
    if properties is None:
        return {}
    return {local(p.tag): (p.text or "").strip() for p in properties
            if OWN_PROPERTY.match(local(p.tag)) and (p.text or "").strip().endswith("-SNAPSHOT")}


def artifacts_versioned_by(project_dir, prop):
    """groupId:artifactId of every dependency (or plugin) in the reactor whose version is ${prop}."""
    found = []
    for pom in sorted(project_dir.rglob("pom.xml")):
        if any(part in ("target", "node_modules") for part in pom.parts):
            continue
        for element in ET.parse(pom).iter():
            if local(element.tag) in ("dependency", "plugin") and child_text(element, "version") == "${" + prop + "}":
                group, artifact = child_text(element, "groupId"), child_text(element, "artifactId")
                if group and artifact and (group, artifact) not in found:
                    found.append((group, artifact))
    return found


def repositories(root_pom):
    repos = []
    for section in root_pom.getroot():
        if local(section.tag) == "repositories":
            for repo in children(section, "repository"):
                entry = (child_text(repo, "id"), child_text(repo, "url").rstrip("/"))
                if entry not in repos:
                    repos.append(entry)
    if all(url != CENTRAL[1] for _, url in repos):
        repos.append(CENTRAL)
    return repos


def credentials(settings_path):
    if not settings_path.exists():
        return {}
    expand = lambda v: re.sub(r"\$\{env\.(\w+)\}", lambda m: os.environ.get(m.group(1), ""), v or "")
    servers = {}
    for server in ET.parse(settings_path).iter():
        if local(server.tag) == "server":
            servers[child_text(server, "id")] = (expand(child_text(server, "username")),
                                                 expand(child_text(server, "password")))
    return servers


def versions_in(repo, creds, group, artifact):
    repo_id, url = repo
    metadata_url = f"{url}/{group.replace('.', '/')}/{artifact}/maven-metadata.xml"
    request = urllib.request.Request(metadata_url, headers={"User-Agent": "Apache-Maven/3.9 (pin-own-releases)"})
    if repo_id in creds and creds[repo_id][0]:
        token = base64.b64encode(f"{creds[repo_id][0]}:{creds[repo_id][1]}".encode()).decode()
        request.add_header("Authorization", f"Basic {token}")
    # Central rate-limits now and then (429) and any repository can hiccup: retry those, with a growing pause
    for attempt in range(6):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                return [v.text.strip() for v in ET.fromstring(response.read()).iter("version") if v.text]
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return []
            if e.code != 429 and e.code < 500:
                raise SystemExit(f"{metadata_url}: HTTP {e.code}")
            failure = f"HTTP {e.code}"
        except urllib.error.URLError as e:
            failure = str(e.reason)
        time.sleep(2 ** attempt)
    raise SystemExit(f"{metadata_url}: {failure}, six times")


def version_key(version):
    return tuple(int(n) if n.isdigit() else -1 for n in re.split(r"[.-]", version))


def newest_release(repos, creds, artifacts):
    """The artifacts of one property are one library, released together: the first one any repository knows
    answers for all of them, so a library of five artifacts costs one lookup per repository, not five."""
    for group, artifact in artifacts:
        releases = {v for repo in repos for v in versions_in(repo, creds, group, artifact)
                    if not NOT_A_RELEASE.search(v)}
        if releases:
            return max(releases, key=version_key)
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("project_dir", nargs="?", default=".")
    parser.add_argument("--settings", default=str(Path.home() / ".m2" / "settings.xml"))
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    project_dir = Path(args.project_dir).resolve()
    pom_path = project_dir / "pom.xml"
    root_pom = ET.parse(pom_path)
    repos, creds = repositories(root_pom), credentials(Path(args.settings))

    pins, missing = {}, []
    for prop, current in own_snapshot_properties(root_pom).items():
        artifacts = artifacts_versioned_by(project_dir, prop)
        release = newest_release(repos, creds, artifacts) if artifacts else None
        if release is None:
            missing.append(f"{prop} ({current}): no release of {', '.join(':'.join(a) for a in artifacts) or 'any artifact'}"
                           f" in {', '.join(r[0] for r in repos)}")
        else:
            pins[prop] = (current, release)

    if missing:
        sys.exit("Nothing changed; no release found for:\n  " + "\n  ".join(missing))

    text = pom_path.read_text(encoding="utf-8")
    for prop, (current, release) in pins.items():
        text, count = re.subn(rf"(<{re.escape(prop)}>)\s*{re.escape(current)}\s*(</{re.escape(prop)}>)",
                              rf"\g<1>{release}\g<2>", text)
        if count != 1:
            sys.exit(f"Nothing changed; {prop} is not set exactly once in {pom_path}")
        print(f"{prop}: {current} -> {release}")
    if pins and not args.dry_run:
        pom_path.write_text(text, encoding="utf-8")
    if not pins:
        print("No -SNAPSHOT dependency of ours to pin.")


if __name__ == "__main__":
    main()
