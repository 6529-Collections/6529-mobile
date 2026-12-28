"""Regression checks for stale simulator evidence and native cold-link evidence."""

import ast
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

DIRECTORY = Path(__file__).resolve().parent
DEEP_LINK = "mobile6529://navigate/messages/encrypted"


class FirstPhaseReached(Exception):
    """Stop before launching a simulator; inspect the runner's reset boundary."""


class RunnerContracts(unittest.TestCase):
    def test_ios_discards_previous_phase_results_after_stopping_the_old_process(self):
        tree = ast.parse((DIRECTORY / "ios_run.py").read_text())
        functions = [node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == "run_steps"]
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / "results.jsonl"
            log.write_text(json.dumps({"kind": "result", "label": "first"}) + "\n")
            stopped = []

            def terminate():
                stopped.append(True)
                # The old process can emit one last record while terminating.
                with log.open("a") as stream:
                    stream.write(json.dumps({"kind": "result", "label": "second"}) + "\n")

            def configure(*_args):
                self.assertTrue(stopped)
                self.assertEqual(log.read_text(), "", "old phase labels must not satisfy this invocation")
                raise FirstPhaseReached()

            namespace = {"os": os, "terminate": terminate, "probe_dir": lambda: directory, "configure": configure}
            exec(compile(ast.Module(body=functions, type_ignores=[]), "ios_run.py", "exec"), namespace)
            with self.assertRaises(FirstPhaseReached):
                namespace["run_steps"]()

    def test_ios_waits_for_the_redirect_destination(self):
        tree = ast.parse((DIRECTORY / "ios_run.py").read_text())
        functions = [node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == "follow_link"]
        events = [{"kind": "location", "label": "cold", "pathname": path}
                  for path in ("/messages/encrypted", "/messages/other", "/messages")]
        namespace = {
            "LINK_PATH": "/messages",
            "records": lambda: events,
            "wait_for": lambda check, *_: next((row for row in events if check(row)), None),
        }
        exec(compile(ast.Module(body=functions, type_ignores=[]), "ios_run.py", "exec"), namespace)
        self.assertEqual(namespace["follow_link"]("cold", 0, 1)["pathname"], "/messages")
        events.pop()
        self.assertFalse(namespace["follow_link"]("cold", 0, 1)["ok"])

    def test_android_report_rejects_pathname_only_cold_link_success(self):
        first_keys = ["evalControl", "wasmMinimal", "wasmMls", "indexedDB", "cryptoKeyIndexedDB", "webLocks", "broadcastChannel", "ed25519", "ed25519IndexedDB"]
        second_keys = ["idbPersisted", "cryptoKeyPersisted", "ed25519KeyPersisted", "idbDeleted"]
        data = {
            "platform": "Android",
            "site": "https://6529.io",
            "deepLink": DEEP_LINK,
            "steps": {
                "first": {
                    "env": {"origin": "https://6529.io", "userAgent": "Chrome/156 6529Mobile/1.4", "capacitor": True},
                    "checks": {key: {"ok": True} for key in first_keys},
                },
                "second": {"checks": {key: {"ok": True} for key in second_keys}},
                "warmLink": {"ok": True, "pathname": "/messages", "appUrlOpen": [DEEP_LINK]},
                "coldLink": {"ok": True, "pathname": "/messages", "appUrlOpen": []},
            },
        }
        with tempfile.TemporaryDirectory() as directory:
            result_file = Path(directory) / "results.json"
            for launch_url, expected_status in [(None, 1), (DEEP_LINK + "/wrong", 1), (DEEP_LINK, 0)]:
                with self.subTest(launch_url=launch_url):
                    data["steps"]["coldLink"]["launchUrl"] = launch_url
                    result_file.write_text(json.dumps(data))
                    result = subprocess.run(
                        [sys.executable, "-I", str(DIRECTORY / "report.py"), str(result_file), "--profile", "current", "--enforce"],
                        capture_output=True, text=True,
                        env={key: value for key, value in os.environ.items() if key != "GITHUB_STEP_SUMMARY"},
                        check=False,
                    )
                    self.assertEqual(result.returncode, expected_status, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
