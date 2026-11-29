#!/usr/bin/env python3
"""Host-only F1 Android checks. Build APKs in Docker before invoking this script."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET


def terminate_debug_main(adb, process_id):
    """Inject process death under the debuggable package UID; never Force Stop or root."""
    if not re.fullmatch(r'[1-9][0-9]*', process_id):
        raise RuntimeError('Expected exactly one positive main process ID.')
    adb('shell', 'run-as', 'network.orion', 'kill', '-9', process_id)


def visible_bounds(node):
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    if match:
        left, top, right, bottom = map(int, match.groups())
        if left < right and top < bottom:
            return left, top, right, bottom
    return None


def find_text(text, read_nodes, *, scroll_with=None):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        page = [node for node in read_nodes() if node.get('package') == 'network.orion']
        for node in page:
            if text in (node.get('text'), node.get('content-desc')) and (bounds := visible_bounds(node)):
                return bounds
        if scroll_with:
            for node in page:
                if node.get('scrollable') == 'true' and (bounds := visible_bounds(node)):
                    left, top, right, bottom = bounds
                    x = str((left + right) // 2)
                    margin = (bottom - top) // 4
                    scroll_with('shell', 'input', 'swipe', x, str(bottom - margin), x, str(top + margin), '450')
                    break
        time.sleep(0.5)
    raise RuntimeError('Expected UI text was not found: ' + text)


def open_diagnostics(adb, read_nodes):
    def tap(label, scroll_with=None):
        left, top, right, bottom = find_text(label, read_nodes, scroll_with=scroll_with)
        adb('shell', 'input', 'tap', str((left + right) // 2), str((top + bottom) // 2))

    tap('Arquivo')
    tap('Recursos')
    tap('Diagnóstico', scroll_with=adb)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--environment', required=True, choices=['ANDROID_EMULATOR', 'PHYSICAL_DEVICE'])
    parser.add_argument('--adb', default=shutil.which('adb'))
    parser.add_argument('--evidence-dir', type=Path, required=True)
    args = parser.parse_args()
    if not args.adb:
        parser.error('Pass the host ADB executable with --adb.')
    root = Path(__file__).resolve().parents[2]
    artifacts = [root / 'app/build/outputs/apk/debug/app-debug.apk',
                 root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    if not all(path.is_file() for path in artifacts):
        parser.error('Build :app:assembleDebug :app:assembleDebugAndroidTest in Docker first.')
    args.evidence_dir.mkdir(parents=True, exist_ok=True)

    def adb(*command, check=True):
        result = subprocess.run([args.adb, '-s', args.serial, *command], capture_output=True,
                                text=True, timeout=180, check=False)
        if check and result.returncode:
            raise RuntimeError('ADB command failed: ' + ' '.join(command[:3]) + '\n' +
                               result.stdout.strip() + '\n' + result.stderr.strip())
        return result.stdout.strip()

    emulated = adb('shell', 'getprop', 'ro.kernel.qemu') == '1'
    if emulated != (args.environment == 'ANDROID_EMULATOR'):
        parser.error('Declared environment does not match device ro.kernel.qemu.')
    report = {
        'environment': args.environment,
        'androidRuntimeEvidence': 'NON_DEFINITIVE' if emulated else 'DEFINITIVE',
        'apiLevel': adb('shell', 'getprop', 'ro.build.version.sdk'),
        'manufacturer': adb('shell', 'getprop', 'ro.product.manufacturer'),
        'model': adb('shell', 'getprop', 'ro.product.model'),
        'abi': adb('shell', 'getprop', 'ro.product.cpu.abi'),
        'toolchainProfile': 'orion_toolchain_f1_native_2026_11_03',
        'androidBuild': adb('shell', 'getprop', 'ro.build.fingerprint'),
        'pageSize': adb('shell', 'getconf', 'PAGE_SIZE'),
        'commit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'workingTreeDirty': bool(subprocess.check_output(['git', 'status', '--porcelain'], cwd=root, text=True)),
        'artifactSha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in artifacts},
        'checks': {},
    }

    def instrument(name, runtime_only=False):
        command = ['shell', 'am', 'instrument', '-w']
        if runtime_only:
            command += ['-e', 'class', 'network.orion.app.FoundationRuntimeTest']
        output = adb(*command, 'network.orion.test/androidx.test.runner.AndroidJUnitRunner')
        (args.evidence_dir / (name + '.txt')).write_text(output + '\n')
        match = re.search(r'OK \((\d+) tests?\)', output)
        if not match or 'FAILURES!!!' in output or 'INSTRUMENTATION_FAILED' in output:
            raise RuntimeError('Instrumentation failed: ' + name)
        report['checks'][name] = {'result': 'PASS', 'tests': int(match.group(1))}

    def launch():
        adb('shell', 'am', 'start', '-W', '-a', 'android.intent.action.MAIN',
            '-c', 'android.intent.category.LAUNCHER', '-n', 'network.orion/network.orion.app.MainActivity')

    def pid():
        return adb('shell', 'pidof', 'network.orion', check=False)

    def nodes():
        location = '/sdcard/orion_f1_ui.xml'
        adb('shell', 'uiautomator', 'dump', location)
        try:
            return list(ET.fromstring(adb('shell', 'cat', location)).iter('node'))
        finally:
            adb('shell', 'rm', '-f', location)

    try:
        for artifact in artifacts:
            adb('install', '-r', '-t', str(artifact))
        instrument('initial_instrumentation')
        launch()
        open_diagnostics(adb, nodes)
        find_text('Contrato IPC: 1.0', nodes)
        before = pid()
        if not before:
            raise RuntimeError('Main process is absent before recreation test.')
        adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
        time.sleep(1)
        if pid() != before:
            raise RuntimeError('Main process changed before controlled termination.')
        terminate_debug_main(adb, before)
        deadline = time.monotonic() + 15
        while pid() and time.monotonic() < deadline:
            time.sleep(0.5)
        if pid():
            raise RuntimeError('Android did not kill the background process.')
        launch()
        after = pid()
        if not after or before == after:
            raise RuntimeError('Main process was not recreated.')
        find_text('Contrato IPC: 1.0', nodes)
        report['checks']['process_recreation_and_navigation'] = {
            'result': 'PASS', 'beforePid': before, 'afterPid': after, 'terminationMethod': 'RUN_AS_SIGKILL',
        }
        instrument('after_process_recreation', runtime_only=True)
        adb('shell', 'am', 'force-stop', 'network.orion')
        time.sleep(1)
        if pid():
            raise RuntimeError('Package unexpectedly running after Force Stop.')
        launch()
        instrument('after_allowed_force_stop_return', runtime_only=True)
        report['result'] = 'PASS'
    except Exception as error:
        report['result'] = 'FAIL'
        report['failureType'] = type(error).__name__
        raise
    finally:
        (args.evidence_dir / 'runtime-report.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
