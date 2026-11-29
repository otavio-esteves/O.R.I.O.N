#!/usr/bin/env bash
# Stage explicitly supplied, consented PCM in the standalone instrumentation package.
# Usage: measure-speaker-cohorts.sh ADB_SERIAL SPEAKER_ONNX COHORT_DIRECTORY COSINE_THRESHOLDS
set -euo pipefail
[[ $# == 4 ]] || { echo 'Expected serial, ONNX model, cohort directory and preselected cosine thresholds.' >&2; exit 2; }
serial=$1 model=$2 samples=$3 thresholds=$4
[[ "$thresholds" =~ ^-?[0-9]+([.][0-9]+)?(,-?[0-9]+([.][0-9]+)?){0,7}$ ]] || { echo 'Invalid cosine thresholds.' >&2; exit 2; }
adb=( "${ADB:-adb}" -s "$serial" )
package=network.orion.voice.service.test
session=$(python3 -c 'import uuid; print(uuid.uuid4())')
dest="no_backup/orion_speaker_$session"
device() { "${adb[@]}" shell -T run-as "$package" "$@"; }
stage() { device tee "$dest/$2" < "$1" > /dev/null; }
cleanup() { device rm -rf "$dest" || echo 'Remove the staged copies from the test package after reconnecting.' >&2; }

[[ -r "$model" && -r "$samples/enrollment.pcm" ]] || { echo 'Missing ONNX or enrollment fixture.' >&2; exit 2; }
device mkdir -p no_backup
device mkdir "$dest"
trap cleanup EXIT
stage "$model" speaker.onnx
stage "$samples/enrollment.pcm" enrollment.pcm
shopt -s nullglob
for cohort in holdout others replay; do
    clips=( "$samples/$cohort/"*.pcm )
    (( ${#clips[@]} >= 1 && ${#clips[@]} <= 64 )) || { echo "Expected 1–64 PCM clips in $cohort." >&2; exit 2; }
    device mkdir "$dest/$cohort"
    for index in "${!clips[@]}"; do
        printf -v name '%03d.pcm' "$index"
        stage "${clips[index]}" "$cohort/$name"
    done
done

result=$("${adb[@]}" shell am instrument -w -r \
    -e class network.orion.voice.service.OrionSpeakerCohortTest#measureSeparateCohorts \
    -e orion_speaker_session "$session" -e orion_cosine_thresholds "$thresholds" \
    "$package/androidx.test.runner.AndroidJUnitRunner")
metric=$(sed -n 's/^INSTRUMENTATION_STATUS: orion_speaker_metrics=//p' <<< "$result" | tr -d '\r')
if [[ -z "$metric" || "$result" != *'OK (1 test)'* ]]; then
    echo 'Speaker measurement did not complete. Check the build, file sizes, and independent clips.' >&2
    exit 1
fi
printf '%s\n' "$metric"
