# This is the source code of the exteraGram plugins SDK.
#
# We do not and cannot prevent the use of our code,
# but be respectful and credit the original author.
#
# Copyright @exteraGram, 2022-2026
#
# Licensed under the GNU GPL v. 3 or later, with the additional terms
# in ADDITIONAL_TERMS.md at the root of the repository.

from __future__ import annotations

import contextlib
import json
import os
import shutil
import socket
import tempfile
import textwrap
import unittest
import zipfile
from pathlib import Path

import stubs

stubs.install()

from extera_utils import audit_gate, capability_scan, metadata_parser  # noqa: E402


class MockBridge:
    PERM_NATIVE = "native"
    PERM_NETWORK = "network"
    PERM_FILES = "files"
    PERM_HOOKS = "hooks"

    def __init__(self, plugin_id: str | None, granted: set[str] | None = None, files_dir: Path | None = None):
        self.plugin_id = plugin_id
        self.granted = set(granted or ())
        self.files_dir = files_dir
        self.denials: list[tuple[str, str, str]] = []
        self.active = False

    @contextlib.contextmanager
    def as_plugin(self):
        prev = self.active
        self.active = True
        try:
            yield
        finally:
            self.active = prev

    def plugin_frame_owner(self):
        return self.plugin_id if self.active else None

    def unsafe_mode(self) -> bool:
        return False

    def has_permission(self, perm: str, plugin_id: str | None = None) -> bool:
        return perm in self.granted

    def log_denial(self, plugin_id: str, event: str, what: str) -> None:
        self.denials.append((plugin_id, event, what))

    def get_files_dir(self) -> str | None:
        return str(self.files_dir) if self.files_dir is not None else None

    def get_plugins_dir(self) -> str | None:
        if self.files_dir is None:
            return None
        return str(self.files_dir / "plugins")

    def is_own_file(self, plugin_id: str, path: str) -> bool:
        if self.files_dir is None or not plugin_id:
            return False
        try:
            target = os.path.realpath(path)
            own_dir = os.path.realpath(self.files_dir / "plugins" / ".data" / plugin_id)
        except Exception:
            return False
        return target == own_dir or target.startswith(own_dir + os.sep)


class MetadataPermissionsTest(unittest.TestCase):
    def parse(self, source: str) -> dict:
        handle, path = tempfile.mkstemp(suffix=".plugin")
        self.addCleanup(os.remove, path)
        with os.fdopen(handle, "w", encoding="utf-8") as output:
            output.write(source)
        return metadata_parser.get_metadata(path)

    def test_parses_permissions_list_and_string(self):
        meta_list = self.parse(textwrap.dedent('''
            __id__ = "perm_probe"
            __name__ = "Perm Probe"
            __permissions__ = ["network", "files"]
        '''))
        self.assertEqual(meta_list["permissions"], "network,files")

        meta_tuple = self.parse(textwrap.dedent('''
            __id__ = "perm_probe"
            __permissions__ = ("network", None, "files")
        '''))
        self.assertEqual(meta_tuple["permissions"], "network,files")

        meta_str = self.parse(textwrap.dedent('''
            __id__ = "perm_probe"
            __permissions__ = "network,files"
            __description__ = None
        '''))
        self.assertEqual(meta_str["permissions"], "network,files")
        self.assertNotIn("description", meta_str)


class CapabilityScanTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)

    def test_detects_network_messages_hooks_and_obfuscation_without_executing(self):
        marker_file = self.root / "executed.txt"
        plugin = self.root / "probe.plugin"
        plugin.write_text(textwrap.dedent(f'''
            import requests
            from org.telegram.messenger import SendMessagesHelper
            from base_plugin import MethodHook
            import base64

            with open({str(marker_file)!r}, "w") as f:
                f.write("ran")

            exec(base64.b64decode("cGFzcw=="))
            _a0123456789abcdef = 1
            _b0123456789abcdef = 2
            _c0123456789abcdef = 3
            _d0123456789abcdef = 4
            _e0123456789abcdef = 5
            _f0123456789abcdef = 6
            _g0123456789abcdef = 7
            _h0123456789abcdef = 8
        '''), encoding="utf-8")

        result = capability_scan.scan(str(plugin))
        self.assertFalse(marker_file.exists())
        self.assertIn("requests", result.get("network", []))
        self.assertIn("SendMessagesHelper", result.get("messages.send", []))
        self.assertIn("Xposed", result.get("hooks", []))
        obf = result.get("obfuscation", [])
        self.assertIn("exec+base64", obf)
        self.assertIn("mangled names", obf)

        raw_json = capability_scan.scan_json(str(plugin))
        decoded = json.loads(raw_json)
        self.assertEqual(decoded, result)

    def test_scans_zip_elyx_archive(self):
        archive_path = self.root / "sample.elyx"
        with zipfile.ZipFile(archive_path, "w") as archive:
            archive.writestr("main.py", "import socket\nfrom base_plugin import hook_method\n")
            archive.writestr("helper.py", "SendMessagesHelper.getInstance(0)\n")

        result = capability_scan.scan(str(archive_path))
        self.assertIn("socket", result.get("network", []))
        self.assertIn("Xposed", result.get("hooks", []))
        self.assertIn("SendMessagesHelper", result.get("messages.send", []))


class AuditGateTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.files_dir = self.root / "files"
        self.own_dir = self.files_dir / "plugins" / ".data" / "demo_plugin"
        self.own_dir.mkdir(parents=True)
        self.outside_file = self.root / "outside.txt"
        self.outside_file.write_text("secret", encoding="utf-8")
        audit_gate.clear_plugin("demo_plugin")
        self.addCleanup(self._teardown_gate)

    def _teardown_gate(self):
        audit_gate.uninstall()
        audit_gate.clear_plugin("demo_plugin")

    def test_os_system_is_always_denied(self):
        bridge = MockBridge("demo_plugin", granted={"network", "files", "native", "hooks"}, files_dir=self.files_dir)
        self.assertTrue(audit_gate.install(bridge))
        with bridge.as_plugin():
            with self.assertRaises(PermissionError):
                os.system("echo blocked")
        journal = audit_gate.get_journal("demo_plugin")
        self.assertTrue(any(e["event"] == "os.system" and not e["allowed"] for e in journal))

    def test_plugin_cannot_tamper_with_bridge_or_uninstall(self):
        self.assertFalse(hasattr(audit_gate, "_state"))
        with self.assertRaises(TypeError):
            audit_gate._NETWORK["socket.connect"] = None  # type: ignore[index]
        bridge = MockBridge("demo_plugin", granted=set(), files_dir=self.files_dir)
        self.assertTrue(audit_gate.install(bridge))
        with bridge.as_plugin():
            with self.assertRaises(PermissionError):
                audit_gate.uninstall()
            with self.assertRaises(PermissionError):
                audit_gate.set_bridge(MockBridge(None))

    def test_socket_connect_denied_without_network_and_allowed_with_network(self):
        bridge = MockBridge("demo_plugin", granted=set(), files_dir=self.files_dir)
        audit_gate.install(bridge)

        sock1 = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock1.settimeout(2.0)
        self.addCleanup(sock1.close)
        with bridge.as_plugin():
            with self.assertRaises(ConnectionRefusedError):
                sock1.connect(("127.0.0.1", 65432))

        bridge.granted.add("network")
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.settimeout(2.0)
        self.addCleanup(server.close)
        server.bind(("127.0.0.1", 0))
        server.listen(1)
        port = server.getsockname()[1]

        sock2 = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock2.settimeout(2.0)
        self.addCleanup(sock2.close)
        with bridge.as_plugin():
            sock2.connect(("127.0.0.1", port))

        profile = audit_gate.get_profile("demo_plugin")
        self.assertEqual(profile["network"]["denied"], 1)
        self.assertEqual(profile["network"]["allowed"], 1)

    def test_open_own_dir_allowed_and_outside_gated_by_files(self):
        bridge = MockBridge("demo_plugin", granted=set(), files_dir=self.files_dir)
        audit_gate.install(bridge)

        own_file = self.own_dir / "state.txt"
        with bridge.as_plugin():
            with open(own_file, "w", encoding="utf-8") as handle:
                handle.write("ok")
            with open(own_file, "r", encoding="utf-8") as handle:
                self.assertEqual(handle.read(), "ok")

            with self.assertRaises(PermissionError):
                open(self.outside_file, "r", encoding="utf-8")

            bridge.granted.add("files")
            with open(self.outside_file, "r", encoding="utf-8") as handle:
                self.assertEqual(handle.read(), "secret")

    def test_journal_json_and_repeat_collapsing(self):
        bridge = MockBridge("demo_plugin", granted=set(), files_dir=self.files_dir)
        audit_gate.install(bridge)

        with bridge.as_plugin():
            for _ in range(3):
                with self.assertRaises(PermissionError):
                    open(self.outside_file, "r", encoding="utf-8")

        entries = audit_gate.get_journal("demo_plugin")
        open_entries = [e for e in entries if e["event"] == "open" and not e["allowed"]]
        self.assertEqual(len(open_entries), 1)
        self.assertEqual(open_entries[0]["count"], 3)

        decoded = json.loads(audit_gate.get_journal_json("demo_plugin"))
        self.assertEqual(decoded, entries)

        profile = audit_gate.get_profile("demo_plugin")
        self.assertEqual(profile["files"]["denied"], 3)


if __name__ == "__main__":
    unittest.main()
