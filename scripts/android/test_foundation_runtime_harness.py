#!/usr/bin/env python3
"""HOST tests for the host-only ADB harness; no device or ADB commands are executed."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch
from xml.etree.ElementTree import Element

spec = importlib.util.spec_from_file_location(
    'orion_runtime_harness', Path(__file__).with_name('verify-foundation-runtime.py'))
harness = importlib.util.module_from_spec(spec)
spec.loader.exec_module(harness)


class FoundationNavigationTest(unittest.TestCase):
    def test_open_archive_resources_and_scroll_only_when_destination_is_offscreen(self):
        def node(text, bounds, **attributes):
            return Element('node', dict(text=text, bounds=bounds, package='network.orion', **attributes))

        home = [node('Arquivo', '[160,20][240,60]')]
        archive = [node('Recursos', '[10,90][120,150]')]
        below_fold = [node('', '[0,80][240,480]', scrollable='true'), node('Diagnóstico', '[0,0][0,0]')]
        destination = [node('Diagnóstico', '[10,320][230,360]')]
        for requires_scroll in (False, True):
            with self.subTest(requires_scroll=requires_scroll):
                pages = iter([home, archive] + ([below_fold] if requires_scroll else []) + [destination])
                commands = []
                with patch.object(harness.time, 'sleep'):
                    harness.open_diagnostics(lambda *args: commands.append(args), lambda: next(pages))
                expected = [('shell', 'input', 'tap', '200', '40'), ('shell', 'input', 'tap', '65', '120')]
                if requires_scroll:
                    expected.append(('shell', 'input', 'swipe', '120', '380', '120', '180', '450'))
                expected.append(('shell', 'input', 'tap', '120', '340'))
                self.assertEqual(expected, commands)


class ControlledProcessDeathTest(unittest.TestCase):
    def test_single_positive_pid_is_signalled_only_under_package_uid(self):
        calls = []
        harness.terminate_debug_main(lambda *args: calls.append(args), '1234')
        self.assertEqual([('shell', 'run-as', 'network.orion', 'kill', '-9', '1234')], calls)

    def test_group_negative_multiple_and_shell_input_never_reach_adb(self):
        for value in ('', '0', '-1', '-1234', '1 2', '1\n2', '123\n', '+123', '1;id', '$(id)'):
            with self.subTest(value=value):
                calls = []
                with self.assertRaises(RuntimeError):
                    harness.terminate_debug_main(lambda *args: calls.append(args), value)
                self.assertEqual([], calls)

    def test_denied_debug_uid_has_no_force_stop_or_root_fallback(self):
        calls = []

        def denied(*args):
            calls.append(args)
            raise RuntimeError('run-as denied')

        with self.assertRaises(RuntimeError):
            harness.terminate_debug_main(denied, '1234')
        self.assertEqual([('shell', 'run-as', 'network.orion', 'kill', '-9', '1234')], calls)


if __name__ == '__main__':
    unittest.main()
