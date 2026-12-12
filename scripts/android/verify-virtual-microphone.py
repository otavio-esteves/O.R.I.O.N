#!/usr/bin/env python3
"""Diagnose AudioRecord with synthetic pt-BR speech on a dedicated Linux-hosted AVD.

Install the qualification androidTest APK with its verified Parakeet weights and RECORD_AUDIO permission.
Start the Qt AVD with -grpc-use-token and PULSE_SERVER pointing to a private unix socket. Route its
playback to one null sink and set PULSE_SOURCE to the monitor of a second null sink. Install grpcio-tools in a Python
virtual environment. The client generates the gRPC bindings in memory from the installed Android SDK's
emulator/lib/emulator_controller.proto. Set ANDROID_HOME, then run this script with --serial and --avd-name.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import queue
import re
import subprocess
import sys
import threading
import time

import grpc
from google.protobuf.empty_pb2 import Empty


PACKAGE = "network.orion.voice.service.test"
TEST = "network.orion.voice.service.OrionVirtualMicrophoneTest#recognizesPortugueseThroughAudioRecord"
FIXTURE = "voice/service/src/androidTest/assets/reported_words_pt/faber-trailing-bruno.pcm"


def discover(serial, avd):
    directory = Path(os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")) / "avd/running"
    for path in directory.glob("pid_*.ini"):
        fields = dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)
        pid = int(path.stem.removeprefix("pid_"))
        if not Path(f"/proc/{pid}/environ").exists():
            continue
        if fields.get("port.serial") == serial.removeprefix("emulator-") and fields.get("avd.id") == avd:
            if not fields.get("grpc.token"):
                raise RuntimeError("Local AVD requires -grpc-use-token")
            metadata = [("authorization", "Bearer " + fields["grpc.token"])]
            return pid, int(fields["grpc.port"]), metadata
    raise RuntimeError("No local AVD matches the requested serial and name")


def private_audio_endpoint(pid):
    environment = Path(f"/proc/{pid}/environ").read_bytes().split(b"\0")
    settings = dict(field.split(b"=", 1) for field in environment if b"=" in field)
    server = os.fsdecode(settings.get(b"PULSE_SERVER", b""))
    source = os.fsdecode(settings.get(b"PULSE_SOURCE", b""))
    if not server.startswith("unix:/") or not source.endswith(".monitor"):
        raise RuntimeError("Start the dedicated AVD against its private PulseAudio monitor")

    def rows(kind):
        devices = subprocess.check_output(["pactl", "--server", server, "list", "short", kind], text=True, timeout=5)
        return [row.split() for row in devices.splitlines()]

    sinks, sources = rows("sinks"), rows("sources")
    if len(sinks) != 2 or len(sources) != 2 or any(row[2] != "module-null-sink.c" for row in sinks + sources):
        raise RuntimeError("Use two null sinks and their monitors on a private PulseAudio server")
    sink_ids = {row[1]: row[0] for row in sinks}
    source_ids = {row[1]: row[0] for row in sources}
    capture_sink = source.removesuffix(".monitor")
    if source not in source_ids or capture_sink not in sink_ids:
        raise RuntimeError("The configured virtual microphone is missing")
    if any(row[1] == sink_ids[capture_sink] for row in rows("sink-inputs")):
        raise RuntimeError("The fixture sink already carries playback. Route emulator output to the other null sink")
    if any(row[1] != source_ids[source] for row in rows("source-outputs")):
        raise RuntimeError("The audio input is not attached to the fixture monitor")
    return server, capture_sink, int(source_ids[source])


def run_instrumentation(adb, play):
    args = [*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class", TEST,
            "-e", "orion_voice_fixture", "virtual_microphone_bruno",
            PACKAGE + "/androidx.test.runner.AndroidJUnitRunner"]
    instrument = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    messages = queue.Queue()

    def read_status():
        for line in instrument.stdout:
            messages.put(line.rstrip())
        messages.put(None)

    threading.Thread(target=read_status, daemon=True).start()
    deadline = time.monotonic() + 115
    played = passed = False
    try:
        while True:
            line = messages.get(timeout=max(0, deadline - time.monotonic()))
            if line is None:
                break
            print(line, flush=True)
            if line == "INSTRUMENTATION_STATUS: orion_mic_ready=true" and not played:
                play()
                played = True
            if "OK (1 test)" in line:
                passed = True
        if instrument.wait(timeout=5) or not (played and passed):
            raise RuntimeError("Virtual microphone regression did not pass")
    finally:
        if instrument.poll() is None:
            instrument.kill()
            instrument.wait()
            subprocess.run([*adb, "shell", "am", "force-stop", PACKAGE], timeout=10)


def pause_test_process(adb, pid):
    time.sleep(1.05)  # The first words are already playing.
    subprocess.run([*adb, "shell", "run-as", PACKAGE, "kill", "-STOP", pid], check=True, timeout=5)
    try:
        time.sleep(0.55)
    finally:
        subprocess.run([*adb, "shell", "run-as", PACKAGE, "kill", "-CONT", pid], check=True, timeout=5)


def run(sdk, serial, avd_name, pause_reader):
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise RuntimeError("Expected a local emulator serial")
    adb = [str(sdk / "platform-tools/adb"), "-s", serial]
    name = subprocess.check_output([*adb, "emu", "avd", "name"], text=True, timeout=10).splitlines()
    if name != [avd_name, "OK"]:
        raise RuntimeError("Connected AVD name differs from the requested AVD")
    pid, port, metadata = discover(serial, avd_name)
    server, sink, source_id = private_audio_endpoint(pid)
    sys.path.insert(0, str(sdk / "emulator/lib"))
    proto, services = grpc.protos_and_services("emulator_controller.proto")
    clip = (Path(__file__).resolve().parents[2] / FIXTURE).read_bytes()
    rate = 16_000
    data = bytes(rate * 2 // 5) + clip + bytes(rate * 7)  # 200 ms before, 3.5 s after

    playback = ["paplay", "--server", server, "--device", sink, "--raw", "--format=s16le",
                "--rate=16000", "--channels=1"]

    def play():
        subprocess.run(playback, input=data, timeout=20, check=True)

    def play_when_recording():
        # AudioRecord can start before the emulator uncorks its PulseAudio input.
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            streams = json.loads(subprocess.check_output(
                ["pactl", "--server", server, "--format=json", "list", "source-outputs"], timeout=2))
            if any(stream["source"] == source_id and not stream["corked"] and not stream["mute"]
                   and stream["properties"].get("application.process.id") == str(pid) for stream in streams):
                break
            time.sleep(.05)
        else:
            raise RuntimeError("Emulator did not start reading its virtual microphone")
        if not pause_reader:
            return play()
        test_pid = subprocess.check_output([*adb, "shell", "pidof", PACKAGE], text=True, timeout=5).strip()
        if not test_pid.isdecimal():
            raise RuntimeError("Expected the dedicated instrumentation process")
        with ThreadPoolExecutor(max_workers=1) as executor:
            stall = executor.submit(pause_test_process, adb, test_pid)
            play()
            stall.result()

    with grpc.insecure_channel(f"127.0.0.1:{port}") as channel:
        controller = services.EmulatorControllerStub(channel)
        try:
            # This AVD can only see the verified, synthetic PulseAudio monitor.
            controller.setMicrophoneState(proto.MicrophoneState(realAudioEnabled=True), metadata=metadata, timeout=5)
            if not controller.getMicrophoneState(Empty(), metadata=metadata, timeout=5).realAudioEnabled:
                raise RuntimeError("Emulator did not select the private monitor")
            subprocess.run([*adb, "shell", "wm", "dismiss-keyguard"], check=True, timeout=5)
            # Drive the isolated sink with digital silence before and after the finite clip.
            with subprocess.Popen([*playback, "/dev/zero"]) as silence:
                try:
                    run_instrumentation(adb, play_when_recording)
                finally:
                    silence.terminate()
        finally:
            controller.setMicrophoneState(proto.MicrophoneState(realAudioEnabled=False), metadata=metadata, timeout=5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"),
                        help="Android SDK directory, defaults to ANDROID_HOME")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd-name", required=True)
    parser.add_argument("--pause-reader", action="store_true", help="Pause the test process for 550 ms during speech")
    args = parser.parse_args()
    if not args.sdk:
        parser.error("Set ANDROID_HOME or pass --sdk")
    try:
        run(args.sdk, args.serial, args.avd_name, args.pause_reader)
    except grpc.RpcError as error:
        raise SystemExit(f"Emulator gRPC failed ({error.code().name})")
    except queue.Empty:
        raise SystemExit("Timed out waiting for the microphone regression")
    except RuntimeError as error:
        raise SystemExit(str(error))
