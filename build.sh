#!/usr/bin/env bash
set -euo pipefail

project_dir=$(cd "$(dirname "$0")" && pwd)
cd "$project_dir"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$sdk" ]]; then
    echo 'Set ANDROID_HOME to the Android SDK path.' >&2
    exit 1
fi
tools_dir="$sdk/build-tools/35.0.1"
platform="$sdk/platforms/android-35/android.jar"
if [[ ! -f "$platform" || ! -x "$tools_dir/aapt2" ]]; then
    echo 'Install Android SDK Platform 35 and Build Tools 35.0.1.' >&2
    exit 1
fi

output="$project_dir/build"
scratch=$(mktemp -d "$project_dir/.build.XXXXXXXX")
trap 'rm -rf "$scratch"' EXIT
mkdir -p "$output" "$scratch/classes" "$scratch/dex"
manifest=app/src/main/AndroidManifest.xml
apk="$output/OpenChat-Voice.apk"
if [[ "${1:-}" == "--preview" ]]; then
    # Let users try a differently signed build alongside their existing app.
    sed -e 's/package="au.org.openchat.voice"/package="au.org.openchat.voice.preview"/' \
        -e 's/android:name=".MainActivity"/android:name="au.org.openchat.voice.MainActivity"/' \
        -e 's/android:label="OpenChat Voice"/android:label="OpenChat Preview"/' \
        "$manifest" > "$scratch/AndroidManifest.xml"
    manifest="$scratch/AndroidManifest.xml"
    apk="$output/OpenChat-Preview.apk"
fi
sources=()
while IFS= read -r -d '' source; do sources+=("$source"); done < <(find app/src/main/java -name '*.java' -print0)
if [[ -n "${ECJ_JAR:-}" ]]; then
    java -jar "$ECJ_JAR" -source 1.8 -target 1.8 -encoding UTF-8 \
        -classpath "$platform" -d "$scratch/classes" "${sources[@]}"
else
    javac --release 8 -encoding UTF-8 -classpath "$platform" \
        -d "$scratch/classes" "${sources[@]}"
fi

"$tools_dir/aapt2" compile --dir app/src/main/res -o "$scratch/resources.zip"
"$tools_dir/aapt2" link -I "$platform" --manifest "$manifest" \
    -o "$scratch/unsigned.apk" "$scratch/resources.zip"
(
    cd "$scratch/classes"
    zip -q -r "$scratch/classes.jar" .
)
"$tools_dir/d8" --release --min-api 26 --lib "$platform" \
    --output "$scratch/dex" "$scratch/classes.jar"
(
    cd "$scratch/dex"
    zip -q -0 "$scratch/unsigned.apk" classes.dex
)
"$tools_dir/zipalign" -f 4 "$scratch/unsigned.apk" "$scratch/aligned.apk"

# Preserve this local key if you plan to install updates built from this source.
keystore=${OPENCHAT_KEYSTORE:-"$output/openchat-sideload.p12"}
if [[ ! -f "$keystore" ]]; then
    if [[ -n "${OPENCHAT_KEYSTORE:-}" ]]; then
        echo 'The requested OPENCHAT_KEYSTORE does not exist.' >&2
        exit 1
    fi
    keytool -genkeypair -keystore "$keystore" -storetype PKCS12 -storepass android \
        -keypass android -alias openchat -keyalg RSA -keysize 2048 -validity 10000 \
        -dname 'CN=OpenChat Voice Sideload'
fi
if [[ -n "${OPENCHAT_KEYSTORE:-}" ]]; then
    : "${OPENCHAT_KEYSTORE_PASSWORD:?Set OPENCHAT_KEYSTORE_PASSWORD for the custom keystore.}"
else
    OPENCHAT_KEYSTORE_PASSWORD=android
fi
export OPENCHAT_KEYSTORE_PASSWORD
"$tools_dir/apksigner" sign --ks "$keystore" --ks-key-alias "${OPENCHAT_KEY_ALIAS:-openchat}" \
    --ks-pass env:OPENCHAT_KEYSTORE_PASSWORD --out "$apk" "$scratch/aligned.apk"
"$tools_dir/zipalign" -c 4 "$apk"
"$tools_dir/apksigner" verify --verbose "$apk"
printf '%s\n' "$apk"
