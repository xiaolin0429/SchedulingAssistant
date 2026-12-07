#!/usr/bin/env python3
"""Inspect resolved runtime artifacts and verify offline license assets."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import sys
import urllib.error
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
REGISTRY = ASSETS / "open_source_licenses/registry.json"
CATALOG = ROOT / "scripts/open_source_license_sources.json"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
NOTICE_NAME = re.compile(r"(^|/)[^/]*(license|notice|copying|copyright)[^/]*$", re.I)
LICENSE_TERMS = {
    "Apache-2.0": ("Version 2.0", "9. Accepting Warranty", "END OF TERMS AND CONDITIONS"),
    "MIT": ("Permission is hereby granted, free of charge", "THE SOFTWARE IS PROVIDED",
            "The above copyright notice"),
    "BSD-3-Clause": ("Redistribution and use", "Neither the name", "THIS SOFTWARE IS PROVIDED"),
    "BSL-1.0": ("Boost Software License", "machine-executable", "THE SOFTWARE IS PROVIDED"),
    "LicenseRef-Public-Domain": ("public domain",),
}


def fetch_url(url):
    # Use the system TLS trust store, also used by Gradle and curl on macOS.
    response = subprocess.run(
        ["curl", "--silent", "--show-error", "--location", "--max-time", "45",
         "--write-out", "%{http_code}", url], check=True, stdout=subprocess.PIPE).stdout
    status = int(response[-3:])
    if status != 200:
        raise urllib.error.HTTPError(url, status, "Source download failed", {}, None)
    return response[:-3]


def runtime_coordinates(graph):
    return {c["coordinate"] for variant in graph.values() for c in variant["components"]}


def pom_url(coordinate):
    group, artifact, version = coordinate.split(":")
    base = ("https://dl.google.com/dl/android/maven2" if group.startswith("androidx.")
            or group in ("com.google.android.flexbox", "com.google.android.material")
            else "https://jitpack.io" if group.startswith("com.github.")
            else "https://repo.maven.apache.org/maven2")
    return f"{base}/{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.pom"


def archive_notices(data, prefix=""):
    found = {}
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for name in archive.namelist():
            if name.endswith("/"):
                continue
            if NOTICE_NAME.search(name):
                found[prefix + name] = archive.read(name).decode("utf-8")
            elif name.endswith(".jar"):
                found.update(archive_notices(archive.read(name), prefix + name + "!/"))
    return found


def inspect(args):
    graph = json.loads(args.runtime_json.read_text())
    args.evidence_dir.mkdir(parents=True, exist_ok=True)
    artifacts = {}
    for variant in graph.values():
        for artifact in variant["artifacts"]:
            artifacts.setdefault(artifact["coordinate"], set()).add(artifact["file"])
    result = []
    for coordinate in sorted(runtime_coordinates(graph)):
        group, artifact, version = coordinate.split(":")
        cache = args.gradle_cache / group / artifact / version
        poms = sorted(cache.glob("*/*.pom"))
        raw = poms[0].read_bytes() if poms else fetch_url(pom_url(coordinate))
        destination = args.evidence_dir / coordinate.replace(":", "_")
        destination.mkdir(exist_ok=True)
        (destination / "pom.xml").write_bytes(raw)
        pom = ET.fromstring(raw)
        license_info = [
            {key: license.findtext(f"m:{key}", default="", namespaces=NS)
             for key in ("name", "url", "distribution")}
            for license in pom.findall("m:licenses/m:license", NS)
        ]
        notices = {}
        for artifact_path in sorted(artifacts.get(coordinate, [])):
            for name, text in archive_notices(Path(artifact_path).read_bytes()).items():
                notices[name] = text
        (destination / "archive-notices.json").write_text(
            json.dumps(notices, ensure_ascii=False, indent=2) + "\n")
        row = {
            "coordinate": coordinate,
            "name": pom.findtext("m:name", default=artifact, namespaces=NS),
            "pomUrl": pom_url(coordinate),
            "pomSha256": hashlib.sha256(raw).hexdigest(),
            "licenses": license_info,
            "scmUrl": pom.findtext("m:scm/m:url", default="", namespaces=NS),
            "developers": [
                dev.findtext("m:name", default="", namespaces=NS)
                for dev in pom.findall("m:developers/m:developer", NS)
            ],
            "artifacts": sorted(artifacts.get(coordinate, [])),
            "archiveNotices": notices,
        }
        result.append(row)
        print(coordinate, license_info, list(notices))
    (args.evidence_dir / "inventory.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n")


def inspect_sources(args):
    args.evidence_dir.mkdir(parents=True, exist_ok=True)
    rows = []
    for library in json.loads(args.inventory.read_text()):
        coordinate = library["coordinate"]
        if not coordinate.startswith(args.group_prefix) or not library["artifacts"]:
            continue
        group, artifact, version = coordinate.split(":")
        url = library["pomUrl"].removesuffix(".pom") + "-sources.jar"
        cache = args.gradle_cache / group / artifact / version
        sources = sorted(cache.glob("*/*-sources.jar"))
        destination = args.evidence_dir / (coordinate.replace(":", "_") + "-sources.jar")
        try:
            data = (sources[0].read_bytes() if sources else destination.read_bytes()
                    if destination.exists() else fetch_url(url))
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
            rows.append({"coordinate": coordinate, "url": url, "unavailable": True})
            print(f"No published sources: {coordinate}")
            continue
        destination.write_bytes(data)
        headers = {}
        copyrights = set()
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            for name in archive.namelist():
                if not name.endswith((".java", ".kt")):
                    continue
                text = archive.read(name).decode("utf-8")
                for match in re.finditer(r"/\*.*?\*/|(?://[^\n]*\n?)+", text, re.S):
                    header = match.group()
                    if re.search(r"copyright", header, re.I):
                        headers[name] = header
                        copyrights.update(line.strip().lstrip("*").strip()
                                          for line in header.splitlines()
                                          if re.search(r"copyright", line, re.I))
        row = {
            "coordinate": coordinate, "url": url,
            "sha256": hashlib.sha256(data).hexdigest(),
            "archiveNotices": archive_notices(data),
            "copyrights": sorted(copyrights),
            "copyrightHeaders": headers,
        }
        rows.append(row)
        print(coordinate, len(headers), sorted(copyrights), list(row["archiveNotices"]))
    (args.evidence_dir / "sources.json").write_text(
        json.dumps(rows, ensure_ascii=False, indent=2) + "\n")


def generate(args):
    inventory = json.loads(args.inventory.read_text())
    catalog = json.loads(CATALOG.read_text())
    sources = {}
    for path in args.source_inventories:
        sources.update({row["coordinate"]: row for row in json.loads(path.read_text())
                        if not row.get("unavailable")})
    registry = {"schemaVersion": 1, "libraries": [], "documents": {}}
    documents = registry["documents"]
    (ASSETS / "open_source_licenses/texts").mkdir(parents=True, exist_ok=True)
    args.evidence_dir.mkdir(parents=True, exist_ok=True)

    def add_document(identifier, title, text, provenance, licenses=None):
        data = text.encode("utf-8")
        path = f"open_source_licenses/texts/{identifier}.txt"
        if identifier not in documents:
            (ASSETS / path).write_bytes(data)
            documents[identifier] = {
                "title": title, "asset": path, "sha256": hashlib.sha256(data).hexdigest(),
                "licenses": licenses or [], "sources": []
            }
        if provenance not in documents[identifier]["sources"]:
            documents[identifier]["sources"].append(provenance)
        return identifier

    for identifier, document in catalog["documents"].items():
        evidence = args.evidence_dir / f"{identifier}.txt"
        raw = evidence.read_bytes() if evidence.exists() else fetch_url(document["url"])
        evidence.write_bytes(raw)
        text = raw.decode("utf-8")
        if "excerpt" in document:
            if document["excerpt"] not in text:
                raise ValueError(f"Upstream notice changed: {identifier}")
            text = document["excerpt"] + "\n"
        add_document(identifier, document["title"], text, {
            "url": document["url"], "sha256": hashlib.sha256(raw).hexdigest()
        }, document["licenses"])

    for row in inventory:
        coordinate = row["coordinate"]
        names = [license["name"] for license in row["licenses"]]
        if coordinate in catalog["licenseOverrides"]:
            primary = catalog["licenseOverrides"][coordinate]
        elif any("Apache" in name for name in names):
            primary = "Apache-2.0"
        elif names == ["MIT License"]:
            primary = "MIT"
        elif names == ["BSD-3-Clause"]:
            primary = "BSD-3-Clause"
        else:
            raise ValueError(f"Unreviewed license: {coordinate}: {names}")
        licenses = [primary] + catalog["additionalLicenses"].get(coordinate, [])
        references = [catalog["primaryLicenseDocuments"][primary]]
        references.extend(identifier for identifier, document in catalog["documents"].items()
                          if coordinate in document.get("coordinates", []))
        source = sources.get(coordinate)
        if source:
            seen_headers = set()
            for name, header in sorted(source["copyrightHeaders"].items()):
                if header in seen_headers:
                    continue
                seen_headers.add(header)
                identifier = "source-" + hashlib.sha256(header.encode("utf-8")).hexdigest()[:16]
                reference = add_document(identifier, "Source copyright notice", header + "\n", {
                    "url": source["url"] + "!/" + name, "sha256": source["sha256"]
                })
                if reference not in references:
                    references.append(reference)
        archive_notices_info = {}
        for name, text in sorted(row["archiveNotices"].items()):
            identifier = "archive-" + hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]
            reference = add_document(identifier, coordinate + ": " + name, text, {
                "url": row["pomUrl"].removesuffix(".pom") + " (archive: " + name + ")",
                "sha256": hashlib.sha256(text.encode("utf-8")).hexdigest()
            }, [primary])
            references.append(reference)
            archive_notices_info[name] = identifier
        registry["libraries"].append({
            "coordinate": coordinate, "name": row["name"],
            "scope": "runtime" if row["artifacts"] else "metadata",
            "licenses": licenses, "documents": list(dict.fromkeys(references)),
            "pomUrl": row["pomUrl"], "pomSha256": row["pomSha256"],
            "pomLicenses": row["licenses"], "authors": row["developers"],
            "sourceUrl": source["url"] if source else "",
            "sourceSha256": source["sha256"] if source else "",
            "archiveNotices": archive_notices_info
        })
    REGISTRY.write_text(json.dumps(registry, ensure_ascii=False, indent=2) + "\n")
    print(f"Generated {len(inventory)} libraries and {len(documents)} documents")


def verify(args):
    assets = args.assets_dir
    registry_path = assets / "open_source_licenses/registry.json"
    registry = json.loads(registry_path.read_text())
    if registry["schemaVersion"] != 1:
        raise ValueError("Unsupported registry schema")
    libraries = registry["libraries"]
    coordinates = [library["coordinate"] for library in libraries]
    if len(coordinates) != len(set(coordinates)):
        raise ValueError("Duplicate library coordinates")
    documents = registry["documents"]
    used = set()
    for library in libraries:
        if not library["licenses"] or not library["documents"] or not library["pomUrl"]:
            raise ValueError(f"Incomplete license entry: {library['coordinate']}")
        licensed = {license for identifier in library["documents"]
                    for license in documents[identifier]["licenses"]}
        if not set(library["licenses"]).issubset(licensed):
            raise ValueError(f"Missing full license text: {library['coordinate']}")
        used.update(library["documents"])
    if used != set(documents):
        raise ValueError(f"Missing or unused documents: {used ^ set(documents)}")
    for identifier, document in documents.items():
        path = assets / document["asset"]
        if assets.resolve() not in path.resolve().parents:
            raise ValueError(f"Unsafe document path: {identifier}")
        data = path.read_bytes()
        if len(data) < 50 or hashlib.sha256(data).hexdigest() != document["sha256"]:
            raise ValueError(f"Empty or changed document: {identifier}")
        if not document["sources"]:
            raise ValueError(f"Missing document provenance: {identifier}")
        text = data.decode("utf-8")
        for license in document["licenses"]:
            if license not in LICENSE_TERMS or not all(
                    term.lower() in text.lower() for term in LICENSE_TERMS[license]):
                raise ValueError(f"Incomplete license terms: {identifier}: {license}")
    if args.runtime_json:
        graph = json.loads(args.runtime_json.read_text())
        actual = runtime_coordinates(graph)
        registered = set(coordinates)
        if actual != registered:
            raise ValueError(f"Runtime coverage mismatch: missing={actual - registered}, "
                             f"stale={registered - actual}")
        for variant, data in graph.items():
            artifacts = {artifact["coordinate"] for artifact in data["artifacts"]}
            expected = {library["coordinate"] for library in libraries
                        if library["scope"] == "runtime"}
            if artifacts != expected:
                raise ValueError(f"Artifact coverage mismatch: {variant}: {artifacts ^ expected}")
            for artifact in data["artifacts"]:
                library = next(library for library in libraries
                               if library["coordinate"] == artifact["coordinate"])
                notices = archive_notices(Path(artifact["file"]).read_bytes())
                if set(notices) != set(library["archiveNotices"]):
                    raise ValueError(f"Archive notices missing: {artifact['coordinate']}")
                for name, text in notices.items():
                    document = documents[library["archiveNotices"][name]]
                    if hashlib.sha256(text.encode("utf-8")).hexdigest() != document["sha256"]:
                        raise ValueError(f"Archive notice changed: {artifact['coordinate']}: {name}")
        print(f"Runtime coverage: {len(actual)}/{len(actual)}, no missing or stale coordinates")
    if args.apk:
        with zipfile.ZipFile(args.apk) as apk:
            paths = [registry_path.relative_to(assets)] + [
                Path(document["asset"]) for document in documents.values()]
            for path in paths:
                if apk.read("assets/" + path.as_posix()) != (assets / path).read_bytes():
                    raise ValueError(f"APK asset differs from registry: {path}")
        print(f"APK offline assets verified: {args.apk}")
    print(f"Verified {len(libraries)} libraries and {len(documents)} complete documents")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    inspection = commands.add_parser("inspect", help="Read POMs and bundled JAR/AAR notices")
    inspection.add_argument("--runtime-json", type=Path, required=True)
    inspection.add_argument("--evidence-dir", type=Path, required=True)
    inspection.add_argument("--gradle-cache", type=Path, default=Path.home()
                            / ".gradle/caches/modules-2/files-2.1")
    inspection.set_defaults(run=inspect)
    source_inspection = commands.add_parser("inspect-sources",
                                           help="Read exact-version source JAR license headers")
    source_inspection.add_argument("--inventory", type=Path, required=True)
    source_inspection.add_argument("--evidence-dir", type=Path, required=True)
    source_inspection.add_argument("--group-prefix", default="")
    source_inspection.add_argument("--gradle-cache", type=Path, default=Path.home()
                                   / ".gradle/caches/modules-2/files-2.1")
    source_inspection.set_defaults(run=inspect_sources)
    generation = commands.add_parser("generate", help="Bundle reviewed licenses and source notices")
    generation.add_argument("--inventory", type=Path, required=True)
    generation.add_argument("--source-inventories", nargs="+", type=Path, required=True)
    generation.add_argument("--evidence-dir", type=Path, required=True)
    generation.set_defaults(run=generate)
    verification = commands.add_parser("verify", help="Verify registry coverage and APK assets")
    verification.add_argument("--assets-dir", type=Path, default=ASSETS)
    verification.add_argument("--runtime-json", type=Path)
    verification.add_argument("--apk", type=Path)
    verification.set_defaults(run=verify)
    args = parser.parse_args()
    try:
        args.run(args)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, ET.ParseError,
            subprocess.CalledProcessError) as error:
        print(f"License verification failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
