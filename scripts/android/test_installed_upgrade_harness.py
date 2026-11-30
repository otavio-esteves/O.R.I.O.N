#!/usr/bin/env python3
"""HOST contract tests; no ADB or device is contacted."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock

SPEC = importlib.util.spec_from_file_location("orion_upgrade_recorder", Path(__file__).with_name("verify-installed-upgrade.py"))
RECORDER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RECORDER)


class InstalledUpgradeRecorderTest(unittest.TestCase):
    def test_invalid_fixture_or_mode_cannot_produce_device_command(self):
        fixture = "00000000-0000-0000-0000-000000000001"
        for mode in ("prepare", "verify"):
            command = RECORDER.instrumentation_command(mode, fixture)
            self.assertIn("network.orion.app.UpgradePersistenceTest", command)
            self.assertEqual(fixture, command[command.index("orion_upgrade_fixture") + 1])
        for mode, value in (("reset", fixture), ("prepare", "../fixture"), ("verify", "0-0-0-0-1")):
            with self.assertRaises(ValueError):
                RECORDER.instrumentation_command(mode, value)

    def test_aborted_or_failed_instrumentation_cannot_be_reported_as_success(self):
        RECORDER.verify_instrumentation("\nTime: 1.0\n\nOK (1 test)\n", "verify")
        for value in ("", "OK (2 tests)", "prefix OK (1 test)", "OK (1 test)\nFAILURES!!!",
                      "OK (1 test)\nINSTRUMENTATION_FAILED", "OK (1 test)\nProcess crashed"):
            with self.assertRaises(RuntimeError):
                RECORDER.verify_instrumentation(value, "verify")

    def test_prepare_failure_reports_the_source_line_without_the_assertion_content(self):
        output = ("java.lang.AssertionError: private fixture data\n"
                  "\tat network.orion.app.UpgradePersistenceTest.seed(UpgradePersistenceTest.kt:64)\nFAILURES!!!")
        with self.assertRaises(RuntimeError) as error:
            RECORDER.verify_instrumentation(output, "prepare")
        self.assertEqual("Upgrade prepare instrumentation did not pass exactly one test (UpgradePersistenceTest.kt:64).",
                         str(error.exception))

    def test_previous_recovery_requires_the_selected_test_to_finish(self):
        cls, method = RECORDER.RECOVERY_TEST
        frame = (f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
                 "INSTRUMENTATION_STATUS: current=1\nINSTRUMENTATION_STATUS: numtests=1\n")
        output = (frame + "INSTRUMENTATION_STATUS_CODE: 1\n" + frame +
                  "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1")
        adb = Mock(return_value=output)
        RECORDER.check_previous_recovery(adb)
        adb.assert_called_once_with("shell", "am", "instrument", "-w", "-r", "-e", "class",
                                    f"{cls}#{method}", RECORDER.RUNNER)
        for invalid in (output.replace(method, "anotherTest"), output.replace("STATUS_CODE: 0", "STATUS_CODE: -3"),
                        "OK (1 test)"):
            with self.assertRaisesRegex(RuntimeError, "Previous installation recovery check failed"):
                RECORDER.check_previous_recovery(Mock(return_value=invalid))

    def test_package_version_must_be_present_and_unambiguous(self):
        self.assertEqual(2, RECORDER.installed_version("  versionCode=2 minSdk=31 targetSdk=37\n"))
        for value in ("", "versionCode=-1", "versionCode=1\nversionCode=2"):
            with self.assertRaises(RuntimeError):
                RECORDER.installed_version(value)


if __name__ == "__main__":
    unittest.main()
