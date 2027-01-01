#!/usr/bin/env python3
# *******************************************************************************
# Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
# This program and the accompanying materials are made available under
# the terms of the Eclipse Public License 2.0 which is available at
# https://www.eclipse.org/legal/epl-2.0
#
# SPDX-License-Identifier: EPL-2.0
#
# Contributors:
#    Erich Oliphant - initial API and implementation
#
# *******************************************************************************
"""Prepare an isolated JaCoCo TIA checkout for Maven Central publishing.

Keeps tia/main POMs aligned with upstream `org.jacoco` coordinates (ADR-0004)
and applies deterministic release-time rewrites in a staging/CI checkout:
1. Rewrites reactor POM coordinates (`org.jacoco` -> target groupId, current
   SNAPSHOT version -> release version) across all POMs.
2. Updates `org.jacoco.build/pom.xml` metadata (URL, SCM, issueManagement,
   fork maintainer developer entry), removes legacy OSSRH
   `<distributionManagement>`, and injects a `central-publish` profile using
   `org.sonatype.central:central-publishing-maven-plugin`.
3. Marks root aggregator `pom.xml` (`artifactId=root`) with
   `<maven.deploy.skip>true</maven.deploy.skip>` so only `org.jacoco.build`
   and publishable modules enter the Central bundle.
4. Rewrites `org.jacoco.tia/pom.xml` `provided` dependency from unpublished
   `org.jacoco.agent.rt` to published `org.jacoco.agent` (`classifier=runtime`).
5. Updates `jacoco-maven-plugin/src/org/jacoco/maven/AbstractAgentMojo.java`
   `AGENT_ARTIFACT_NAME` to match the rewritten groupId without touching JMX
   ObjectName (`org.jacoco:type=Runtime`) or Java package names.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

DEFAULT_GROUP_ID = "io.github.eoliphan.jacoco"
DEFAULT_CENTRAL_PLUGIN_VERSION = "0.12.0"
DEFAULT_SCM_URL = "https://github.com/eoliphan/jacoco"
UPSTREAM_GROUP_ID = "org.jacoco"

GROUP_ID_RE = re.compile(r"^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_-]+)+$")
VERSION_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z-]+)*$")

PUBLISHABLE_POM_DIRS = (
    "org.jacoco.build",
    "org.jacoco.core",
    "org.jacoco.report",
    "org.jacoco.agent",
    "org.jacoco.ant",
    "org.jacoco.cli",
    "jacoco-maven-plugin",
    "org.jacoco.tia",
)


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Rewrite JaCoCo TIA checkout coordinates for Maven Central release."
    )
    parser.add_argument(
        "--repo",
        default=".",
        help="Path to the repository checkout to rewrite (default: current directory).",
    )
    parser.add_argument(
        "--group-id",
        default=DEFAULT_GROUP_ID,
        help=f"Target Maven Central groupId (default: {DEFAULT_GROUP_ID}).",
    )
    parser.add_argument(
        "--version",
        required=True,
        help="Target release version (for example: 0.8.17-tia.1).",
    )
    parser.add_argument(
        "--central-plugin-version",
        default=DEFAULT_CENTRAL_PLUGIN_VERSION,
        help=f"central-publishing-maven-plugin version (default: {DEFAULT_CENTRAL_PLUGIN_VERSION}).",
    )
    parser.add_argument(
        "--scm-url",
        default=DEFAULT_SCM_URL,
        help=f"Fork repository URL for POM SCM metadata (default: {DEFAULT_SCM_URL}).",
    )
    parser.add_argument(
        "--allow-snapshot",
        action="store_true",
        help="Allow a -SNAPSHOT version (for staging/local tests only).",
    )
    parser.add_argument(
        "--allow-dirty",
        action="store_true",
        help="Allow rewriting a git checkout with uncommitted changes.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Validate inputs and print files that would be modified without writing.",
    )
    return parser.parse_args(argv)


def check_clean_git_tree(repo: Path) -> None:
    proc = subprocess.run(
        ["git", "-C", str(repo), "status", "--porcelain"],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            f"Unable to check git status in {repo}: {proc.stderr.strip()}"
        )
    if proc.stdout.strip():
        raise RuntimeError(
            "Refusing to rewrite a dirty git working tree; use a clean staging clone or pass --allow-dirty."
        )


def detect_current_version(root_pom: Path) -> str:
    text = root_pom.read_text(encoding="utf-8")
    m = re.search(r"<version>([^<]+)</version>", text)
    if not m:
        raise RuntimeError(f"Could not detect current version in {root_pom}")
    return m.group(1).strip()


def rewrite_root_pom(text: str, old_version: str, group_id: str, version: str) -> str:
    updated = text.replace(
        f"<groupId>{UPSTREAM_GROUP_ID}</groupId>", f"<groupId>{group_id}</groupId>"
    ).replace(
        f"<version>{old_version}</version>", f"<version>{version}</version>"
    )
    if "<maven.deploy.skip>" not in updated:
        updated = updated.replace(
            "  <packaging>pom</packaging>",
            "  <packaging>pom</packaging>\n\n  <properties>\n    <maven.deploy.skip>true</maven.deploy.skip>\n  </properties>",
            1,
        )
    return updated


def rewrite_build_pom(
    text: str,
    old_version: str,
    group_id: str,
    version: str,
    central_plugin_version: str,
    scm_url: str,
) -> str:
    updated = text.replace(
        f"<groupId>{UPSTREAM_GROUP_ID}</groupId>", f"<groupId>{group_id}</groupId>"
    ).replace(
        f"<version>{old_version}</version>", f"<version>{version}</version>"
    )

    # Update project URL, SCM, and issueManagement to point to the fork.
    updated = updated.replace(
        "  <url>http://jacoco.org</url>",
        f"  <url>{scm_url}</url>",
        1,
    )
    scm_slug = scm_url.removeprefix("https://").removeprefix("http://").rstrip("/")
    scm_block_old = re.search(r"  <scm>.*?</scm>", updated, flags=re.DOTALL)
    if not scm_block_old:
        raise RuntimeError("Could not locate <scm> block in org.jacoco.build/pom.xml")
    scm_block_new = (
        "  <scm>\n"
        f"    <connection>scm:git:https://{scm_slug}.git</connection>\n"
        f"    <developerConnection>scm:git:ssh://git@{scm_slug.replace('/', ':', 1)}.git</developerConnection>\n"
        f"    <url>{scm_url}</url>\n"
        "  </scm>"
    )
    updated = updated.replace(scm_block_old.group(0), scm_block_new, 1)

    issue_block_old = re.search(
        r"  <issueManagement>.*?</issueManagement>", updated, flags=re.DOTALL
    )
    if not issue_block_old:
        raise RuntimeError(
            "Could not locate <issueManagement> block in org.jacoco.build/pom.xml"
        )
    issue_block_new = (
        "  <issueManagement>\n"
        "    <system>GitHub</system>\n"
        f"    <url>{scm_url}/issues</url>\n"
        "  </issueManagement>"
    )
    updated = updated.replace(issue_block_old.group(0), issue_block_new, 1)

    # Append fork maintainer to <developers> while preserving upstream authors.
    if "<id>eoliphan</id>" not in updated:
        dev_entry = (
            "    <developer>\n"
            "      <id>eoliphan</id>\n"
            "      <name>Erich Oliphant</name>\n"
            "      <url>https://github.com/eoliphan</url>\n"
            "      <roles>\n"
            "        <role>TIA Fork Maintainer</role>\n"
            "      </roles>\n"
            "    </developer>\n"
            "  </developers>"
        )
        if "  </developers>" not in updated:
            raise RuntimeError("Could not locate </developers> in org.jacoco.build/pom.xml")
        updated = updated.replace("  </developers>", dev_entry, 1)

    # Remove legacy OSSRH distributionManagement (replaced by Central Publishing plugin).
    dist_block = re.search(
        r"  <distributionManagement>.*?</distributionManagement>\n",
        updated,
        flags=re.DOTALL,
    )
    if dist_block:
        updated = updated.replace(dist_block.group(0), "", 1)

    # Inject central-publish profile for Sonatype Central Portal.
    if "<id>central-publish</id>" not in updated:
        central_profile = f"""    <profile>
      <id>central-publish</id>
      <properties>
        <central.autoPublish>false</central.autoPublish>
        <central.waitUntil>VALIDATED</central.waitUntil>
        <central.skipUpload>false</central.skipUpload>
      </properties>
      <build>
        <plugins>
          <plugin>
            <groupId>org.sonatype.central</groupId>
            <artifactId>central-publishing-maven-plugin</artifactId>
            <version>{central_plugin_version}</version>
            <extensions>true</extensions>
            <configuration>
              <publishingServerId>central</publishingServerId>
              <autoPublish>${{central.autoPublish}}</autoPublish>
              <waitUntil>${{central.waitUntil}}</waitUntil>
              <skipUpload>${{central.skipUpload}}</skipUpload>
              <excludeArtifacts>
                <excludeArtifact>root</excludeArtifact>
                <excludeArtifact>org.jacoco.agent.rt</excludeArtifact>
                <excludeArtifact>org.jacoco.doc</excludeArtifact>
                <excludeArtifact>org.jacoco.examples</excludeArtifact>
                <excludeArtifact>org.jacoco.tests</excludeArtifact>
                <excludeArtifact>org.jacoco.tia.test</excludeArtifact>
              </excludeArtifacts>
            </configuration>
          </plugin>
        </plugins>
      </build>
    </profile>

  </profiles>"""
        if "  </profiles>" not in updated:
            raise RuntimeError("Could not locate </profiles> in org.jacoco.build/pom.xml")
        updated = updated.replace("  </profiles>", central_profile, 1)

    return updated


def rewrite_tia_pom(text: str, old_version: str, group_id: str, version: str) -> str:
    updated = text.replace(
        f"<groupId>{UPSTREAM_GROUP_ID}</groupId>", f"<groupId>{group_id}</groupId>"
    ).replace(
        f"<version>{old_version}</version>", f"<version>{version}</version>"
    )
    # org.jacoco.agent.rt sets maven.deploy.skip=true; point provided dependency
    # at the published org.jacoco.agent runtime classifier jar (which contains
    # the unshaded org.jacoco.agent.rt.TiaRT / ITiaAgent SPI).
    old_dep = (
        "    <dependency>\n"
        "      <groupId>${project.groupId}</groupId>\n"
        "      <artifactId>org.jacoco.agent.rt</artifactId>\n"
        "      <scope>provided</scope>\n"
        "    </dependency>"
    )
    new_dep = (
        "    <dependency>\n"
        "      <groupId>${project.groupId}</groupId>\n"
        "      <artifactId>org.jacoco.agent</artifactId>\n"
        "      <classifier>runtime</classifier>\n"
        "      <scope>provided</scope>\n"
        "    </dependency>"
    )
    if old_dep not in updated:
        raise RuntimeError(
            "Could not locate expected org.jacoco.agent.rt provided dependency in org.jacoco.tia/pom.xml"
        )
    return updated.replace(old_dep, new_dep, 1)


def rewrite_generic_pom(text: str, old_version: str, group_id: str, version: str) -> str:
    return text.replace(
        f"<groupId>{UPSTREAM_GROUP_ID}</groupId>", f"<groupId>{group_id}</groupId>"
    ).replace(
        f"<version>{old_version}</version>", f"<version>{version}</version>"
    )


def rewrite_abstract_agent_mojo(text: str, group_id: str) -> str:
    target = f'\tstatic final String AGENT_ARTIFACT_NAME = "{UPSTREAM_GROUP_ID}:org.jacoco.agent";'
    if target not in text:
        raise RuntimeError(
            "Could not locate AGENT_ARTIFACT_NAME constant in AbstractAgentMojo.java"
        )
    replacement = (
        f'\tstatic final String AGENT_ARTIFACT_NAME = "{group_id}:org.jacoco.agent";'
    )
    return text.replace(target, replacement, 1)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    repo = Path(args.repo).resolve()
    group_id = args.group_id.strip()
    version = args.version.strip()

    if group_id == UPSTREAM_GROUP_ID:
        print(
            "Refusing to prepare Maven Central release under upstream groupId 'org.jacoco'.",
            file=sys.stderr,
        )
        return 2
    if not GROUP_ID_RE.match(group_id):
        print(f"Invalid Maven groupId: {group_id!r}", file=sys.stderr)
        return 2
    if not VERSION_RE.match(version):
        print(f"Invalid Maven version: {version!r}", file=sys.stderr)
        return 2
    if version.endswith("-SNAPSHOT") and not args.allow_snapshot:
        print(
            f"Refusing SNAPSHOT version {version!r} without --allow-snapshot.",
            file=sys.stderr,
        )
        return 2

    root_pom = repo / "pom.xml"
    build_pom = repo / "org.jacoco.build" / "pom.xml"
    tia_pom = repo / "org.jacoco.tia" / "pom.xml"
    mojo_file = (
        repo
        / "jacoco-maven-plugin"
        / "src"
        / "org"
        / "jacoco"
        / "maven"
        / "AbstractAgentMojo.java"
    )
    for required in (root_pom, build_pom, tia_pom, mojo_file):
        if not required.is_file():
            print(f"Required file not found: {required}", file=sys.stderr)
            return 2

    if not args.dry_run and not args.allow_dirty:
        try:
            check_clean_git_tree(repo)
        except RuntimeError as exc:
            print(str(exc), file=sys.stderr)
            return 2

    old_version = detect_current_version(root_pom)
    all_poms = sorted(
        p
        for p in repo.rglob("pom.xml")
        if "target" not in p.parts and ".git" not in p.parts
    )

    planned_writes: list[tuple[Path, str]] = []
    for pom_path in all_poms:
        original = pom_path.read_text(encoding="utf-8")
        if pom_path == root_pom:
            updated = rewrite_root_pom(original, old_version, group_id, version)
        elif pom_path == build_pom:
            updated = rewrite_build_pom(
                original,
                old_version,
                group_id,
                version,
                args.central_plugin_version.strip(),
                args.scm_url.strip(),
            )
        elif pom_path == tia_pom:
            updated = rewrite_tia_pom(original, old_version, group_id, version)
        else:
            updated = rewrite_generic_pom(original, old_version, group_id, version)
        if updated != original:
            planned_writes.append((pom_path, updated))

    mojo_original = mojo_file.read_text(encoding="utf-8")
    mojo_updated = rewrite_abstract_agent_mojo(mojo_original, group_id)
    if mojo_updated != mojo_original:
        planned_writes.append((mojo_file, mojo_updated))

    # Sanity-verify zero remaining upstream org.jacoco groupIds in publishable POMs.
    written_map = {path: content for path, content in planned_writes}
    for mod_dir in PUBLISHABLE_POM_DIRS:
        pom_path = repo / mod_dir / "pom.xml"
        content = written_map.get(pom_path) or pom_path.read_text(encoding="utf-8")
        if f"<groupId>{UPSTREAM_GROUP_ID}</groupId>" in content:
            print(
                f"Sanity check failed: {pom_path} still references <groupId>{UPSTREAM_GROUP_ID}</groupId>",
                file=sys.stderr,
            )
            return 1

    if args.dry_run:
        print(
            f"[DRY-RUN] Would rewrite {len(planned_writes)} files: "
            f"{UPSTREAM_GROUP_ID}:{old_version} -> {group_id}:{version}"
        )
        for path, _ in planned_writes:
            print(f"  {path.relative_to(repo)}")
        return 0

    for path, content in planned_writes:
        path.write_text(content, encoding="utf-8")

    print(
        f"Prepared Maven Central release in {repo}: "
        f"{UPSTREAM_GROUP_ID}:{old_version} -> {group_id}:{version} "
        f"({len(planned_writes)} files updated)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
