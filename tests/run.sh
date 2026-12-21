#!/usr/bin/env bash
set -euo pipefail
: "${JSON_JAR:?Set JSON_JAR to an org.json JAR for JVM tests.}"
project=$(cd "$(dirname "$0")/.." && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
package_dir="$project/app/src/main/java/au/org/openchat/voice"
sources=("$package_dir"/{Backup,BackupFile,Config,Conversation,VoiceDetector,Router,SettingsPreset,SpeechChunks,SpeechQueue,Wav}.java "$project/tests/SmokeTest.java" "$project/tests/BackupTest.java")
if [[ -n "${ECJ_JAR:-}" ]]; then
    java -jar "$ECJ_JAR" -source 11 -target 11 -encoding UTF-8 -classpath "$JSON_JAR" \
        -d "$temp" "${sources[@]}"
else
    javac --release 11 -encoding UTF-8 -classpath "$JSON_JAR" -d "$temp" "${sources[@]}"
fi
java -classpath "$temp:$JSON_JAR" au.org.openchat.voice.SmokeTest
