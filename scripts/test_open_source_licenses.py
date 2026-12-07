#!/usr/bin/env python3
"""Regression checks for license coverage without starting Gradle."""

import argparse
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location(
    "open_source_licenses", Path(__file__).with_name("open_source_licenses.py"))
LICENSES = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(LICENSES)


class OpenSourceLicenseVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="license-coverage-test-")
        self.addCleanup(self.temp.cleanup)
        self.assets = Path(self.temp.name) / "assets"
        shutil.copytree(LICENSES.ASSETS, self.assets)
        self.path = self.assets / "open_source_licenses/registry.json"
        self.registry = json.loads(self.path.read_text())
        self.args = argparse.Namespace(assets_dir=self.assets, runtime_json=None, apk=None)

    def verify(self):
        self.path.write_text(json.dumps(self.registry))
        with contextlib.redirect_stdout(io.StringIO()):
            LICENSES.verify(self.args)

    def runtime(self):
        graph = {
            variant: {
                "components": [{"coordinate": row["coordinate"]}
                               for row in self.registry["libraries"]],
                "artifacts": [],
            }
            for variant in ("debugRuntimeClasspath", "releaseRuntimeClasspath")
        }
        path = Path(self.temp.name) / "runtime.json"
        path.write_text(json.dumps(graph))
        self.args.runtime_json = path

    def test_current_registry_and_every_document_are_valid(self):
        self.verify()

    def test_missing_runtime_coordinate_is_rejected(self):
        self.runtime()
        self.registry["libraries"][0]["coordinate"] = "missing:runtime:0"
        with self.assertRaisesRegex(ValueError, "Runtime coverage mismatch"):
            self.verify()

    def test_build_or_test_dependency_cannot_be_added_to_runtime_registry(self):
        self.runtime()
        library = dict(self.registry["libraries"][0])
        library["coordinate"] = "org.robolectric:robolectric:4.11.1"
        self.registry["libraries"].append(library)
        with self.assertRaisesRegex(ValueError, "Runtime coverage mismatch"):
            self.verify()

    def test_duplicate_coordinate_is_rejected(self):
        self.registry["libraries"].append(self.registry["libraries"][0])
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            self.verify()

    def test_missing_document_is_rejected(self):
        document = next(iter(self.registry["documents"].values()))
        (self.assets / document["asset"]).unlink()
        with self.assertRaises(FileNotFoundError):
            self.verify()

    def test_license_name_only_is_rejected_even_with_updated_hash(self):
        document = self.registry["documents"]["apache-2.0"]
        data = b"Apache License 2.0\n" + b"Only a license name, no complete terms.\n" * 3
        (self.assets / document["asset"]).write_bytes(data)
        document["sha256"] = hashlib.sha256(data).hexdigest()
        with self.assertRaisesRegex(ValueError, "Incomplete license terms"):
            self.verify()

    def test_changed_notice_is_rejected(self):
        document = next(iter(self.registry["documents"].values()))
        with (self.assets / document["asset"]).open("ab") as output:
            output.write(b"changed")
        with self.assertRaisesRegex(ValueError, "changed document"):
            self.verify()

    def test_apk_must_contain_all_offline_texts(self):
        apk = Path(self.temp.name) / "licenses.apk"
        self.path.write_text(json.dumps(self.registry))
        with zipfile.ZipFile(apk, "w") as archive:
            archive.write(self.path, "assets/open_source_licenses/registry.json")
        self.args.apk = apk
        with self.assertRaises(KeyError):
            self.verify()


if __name__ == "__main__":
    unittest.main()
