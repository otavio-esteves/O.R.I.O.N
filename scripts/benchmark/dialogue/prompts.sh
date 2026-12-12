#!/bin/bash
# Run in the android-build container after :core:orchestrator:testDebugUnitTest.
set -euo pipefail
folder=scripts/benchmark/dialogue
jars=(core/*/build/intermediates/runtime_library_classes_jar/debug/*/classes.jar)
stdlib=$(ls .gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/*/*/*.jar | sort -V | tail -1)
classpath=$(IFS=:; echo "${jars[*]}:$stdlib")
mkdir -p build/dialogue
for set in development validation transfer roles; do
    java -cp "$classpath" "$folder/DialogueProbe.java" "$folder/$set.tsv" > "build/dialogue/$set.prompts"
done
