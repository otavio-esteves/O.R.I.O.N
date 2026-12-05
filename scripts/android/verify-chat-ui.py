#!/usr/bin/env python3
"""HOST-only, no-model UI runner. Builds stay in Docker; never downloads a GGUF."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys

from android_apk_pair import APK_NAMES, QUALIFICATION_APK_NAMES, SECURITY_APK_NAMES, RunnerFailure, verify_artifacts
from chat_ui_protocol import (
    F8_SELECTED, F9_SELECTED, F10_SELECTED, F11_SELECTED, F12_SELECTED, QUALIFICATION_ONLY, Result, SECURITY_SELECTED, SELECTED, SPOKEN_SELECTED,
    junit_report, parse_instrumentation, test_identities,
)

SUITES = {'chat': SELECTED, 'f8': F8_SELECTED, 'f9': F9_SELECTED,
          'f10': F10_SELECTED, 'f11': F11_SELECTED, 'f12': F12_SELECTED, 'security': SECURITY_SELECTED, 'spoken': SPOKEN_SELECTED}


def spoken_failure(output):
    """Extract only fixed technical labels and a bounded source position from AndroidJUnitRunner."""
    stack = re.search(r'^INSTRUMENTATION_STATUS: stack=([^\r\n]*)((?:\r?\n[ \t]+at [^\r\n]+)*)',
                      output, re.MULTILINE)
    if not stack:
        return {}
    exception, _, message = stack[1].partition(': ')
    diagnostic = {}
    if exception in {
        'java.lang.AssertionError', 'org.junit.ComparisonFailure', 'java.lang.IllegalStateException',
        'java.lang.IllegalArgumentException', 'java.lang.ClassCastException', 'java.lang.NullPointerException',
        'java.lang.SecurityException', 'kotlinx.coroutines.TimeoutCancellationException',
    }:
        diagnostic['exception'] = exception
    frame = re.search(r'^[ \t]+at network\.orion\.app\.reminderdelivery\.OrionSpokenAlarmPlaybackTest'
                      r'(?:\$[A-Za-z0-9_$]+)?\.[A-Za-z0-9_$-]+\(OrionSpokenAlarmPlaybackTest\.kt:([1-9][0-9]{0,3})\)\r?$',
                      stack[2], re.MULTILINE)
    if frame:
        diagnostic['line'] = int(frame[1])
    if exception in {'org.junit.ComparisonFailure', 'java.lang.AssertionError'}:
        for suffix in ('FALLBACK', 'SUPPRESSED'):
            event = 'REMINDER_SPEECH_' + suffix
            if message in (f'expected:<REMINDER_SPOKEN> but was:<{event}>',
                           f'expected:<REMINDER_SP[OKEN]> but was:<REMINDER_SP[EECH_{suffix}]>'):
                diagnostic['observedEvent'] = event
    return diagnostic


def run(adb_path, serial, avd_name, apk_dir, report_dir, suite="chat", qualification_release=False):
    report_dir.mkdir(parents=True, exist_ok=True)
    selected = SUITES[suite]
    expected = test_identities(selected)
    result = Result(expected=expected)
    variant = 'qualificationRelease' if qualification_release else 'debug'
    if qualification_release:
        apk_names = QUALIFICATION_APK_NAMES
    elif suite == 'security':
        apk_names = SECURITY_APK_NAMES
    else:
        apk_names = APK_NAMES
    app_package = next(iter(apk_names))
    test_package = next(reversed(apk_names))
    metadata = {'environment': 'ANDROID_EMULATOR', 'definitiveHardwareEvidence': False, 'variant': variant}
    diagnostics = {}
    installed = []

    def adb(*args, timeout=30):
        response = subprocess.run([str(adb_path), '-s', serial, *args], capture_output=True, text=True, timeout=timeout)
        if response.returncode != 0:
            raise RunnerFailure('ADB_COMMAND_FAILED')
        return response.stdout.strip()

    try:
        if not re.fullmatch(r'emulator-[0-9]{4,5}', serial) or not re.fullmatch(r'[A-Za-z0-9_-]{1,96}', avd_name):
            raise RunnerFailure('INVALID_EMULATOR_SELECTION')
        if qualification_release and suite != 'chat':
            raise RunnerFailure('INVALID_QUALIFICATION_SUITE')
        hashes = verify_artifacts(apk_dir, apk_names)
        metadata['apkHashes'] = hashes
        if adb('shell', 'getprop', 'ro.kernel.qemu') != '1' or adb('emu', 'avd', 'name').splitlines() != [avd_name, 'OK']:
            raise RunnerFailure('EMULATOR_OWNERSHIP_MISMATCH')
        if adb('shell', 'getprop', 'sys.boot_completed') != '1':
            raise RunnerFailure('EMULATOR_NOT_BOOTED')
        packages = adb('shell', 'pm', 'list', 'packages', '-u', app_package).splitlines()
        if any(not re.fullmatch(r'package:[A-Za-z0-9_.]+', line) for line in packages):
            raise RunnerFailure('INVALID_PACKAGE_INVENTORY')
        if any(f'package:{package}' in packages for package in apk_names):
            raise RunnerFailure('PREEXISTING_PACKAGE')
        for prop, key in [('ro.build.version.sdk', 'api'), ('ro.product.cpu.abi', 'abi'), ('ro.build.fingerprint', 'buildFingerprint')]:
            value = adb('shell', 'getprop', prop)
            if not re.fullmatch(r'[A-Za-z0-9_./:;,+\-]{1,255}', value):
                raise RunnerFailure('INVALID_RUNTIME_METADATA')
            metadata[key] = value
        metadata['pageSize'] = int(adb('shell', 'getconf', 'PAGE_SIZE'))
        for setting in ('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale'):
            adb('shell', 'settings', 'put', 'global', setting, '0')
        adb('shell', 'settings', 'put', 'system', 'screen_off_timeout', '2147483647')
        adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
        adb('shell', 'wm', 'dismiss-keyguard')
        for package, filename in apk_names.items():
            # Package Manager -R refuses replacement even if a package appears after preflight.
            if adb('install', '--no-incremental', '-R', '-t', str(apk_dir / filename), timeout=90).splitlines()[-1:] != ['Success']:
                raise RunnerFailure('INSTALL_FAILED')
            installed.append(package)
            location = adb('shell', 'pm', 'path', package)
            if not re.fullmatch(r'package:/data/app/[A-Za-z0-9_./=+~\-]+/base\.apk', location):
                raise RunnerFailure('INSTALLED_PACKAGE_MISMATCH')
            proof = adb('shell', 'sha256sum', location.removeprefix('package:')).split()
            if len(proof) != 2 or proof[0] != hashes[filename]:
                raise RunnerFailure('INSTALLED_HASH_MISMATCH')
        if suite in {"f8", "f12", "spoken"}:
            adb('shell', 'pm', 'grant', app_package, 'android.permission.POST_NOTIFICATIONS')
        extra = []
        if suite == "spoken":
            adb('shell', 'appops', 'set', app_package, 'SCHEDULE_EXACT_ALARM', 'allow')
            extra = ['-e', 'orion_speech_playback', 'offline']
        filters = []
        for cls, methods in selected.items():
            if cls in QUALIFICATION_ONLY:
                filters.extend(f'{cls}#{method}' for method in sorted(methods))
            else:
                filters.append(cls)
        response = subprocess.run([str(adb_path), '-s', serial, 'shell', 'am', 'instrument', '-w', '-r', *extra,
            '-e', 'class', ','.join(filters), f'{test_package}/androidx.test.runner.AndroidJUnitRunner'],
            capture_output=True, text=True, timeout=600 if suite == 'chat' else 300)
        result = parse_instrumentation(response.stdout + '\n' + response.stderr, response.returncode, expected)
        if suite == 'spoken' and result.failed == expected:
            diagnostic = spoken_failure(response.stdout)
            if diagnostic:
                diagnostics['spokenFailure'] = diagnostic
        if suite == 'f9' and result.successful:
            timing = re.search(r'^INSTRUMENTATION_RESULT: orion_reminder_draft_latency=samples=(\d{1,4}) p50_us=(\d{1,9}) p95_us=(\d{1,9})\s*$',
                               response.stdout, re.MULTILINE)
            if timing:
                metadata['reminderInterpretation'] = dict(zip(('samples', 'p50Us', 'p95Us'), map(int, timing.groups())))
    except RunnerFailure as failure:
        result.errors.append(str(failure))  # Fixed technical codes only.
    except subprocess.TimeoutExpired:
        result.errors.append('RUNNER_TIMEOUT')
    except (OSError, ValueError, UnicodeError):
        result.errors.append('RUNNER_INFRASTRUCTURE_FAILURE')
    finally:
        for package in reversed(installed):
            try:
                adb('shell', 'am', 'force-stop', package)
                if adb('uninstall', package, timeout=60) != 'Success':
                    raise RunnerFailure('UNINSTALL_FAILED')
            except (RunnerFailure, subprocess.TimeoutExpired, OSError):
                result.errors.append('CLEANUP_FAILED')
        summary = result.summary() | diagnostics
        (report_dir / 'summary.json').write_text(json.dumps(metadata | summary, indent=2) + '\n')
        (report_dir / 'junit.xml').write_text(junit_report(result))
    # Raw instrumentation output and exception text may include drafts: never print/export them.
    print(json.dumps(summary, sort_keys=True))
    return 0 if result.successful else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', required=True, type=Path)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--avd-name', required=True, help='Explicit task-owned AVD, never an arbitrary connected device')
    parser.add_argument('--apk-dir', required=True, type=Path)
    parser.add_argument('--report-dir', required=True, type=Path)
    parser.add_argument('--suite', choices=tuple(SUITES), default='chat')
    parser.add_argument('--qualification-release', action='store_true', help='Use the minified no-model chat APK pair')
    args = parser.parse_args()
    return run(args.adb, args.serial, args.avd_name, args.apk_dir, args.report_dir, args.suite, args.qualification_release)


if __name__ == '__main__':
    sys.exit(main())
