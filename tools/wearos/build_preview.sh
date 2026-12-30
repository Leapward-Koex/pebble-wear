#!/usr/bin/env bash
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
source_apk=$(realpath "${1:?Expected a verified upstream watch APK}")
version_code=${2:?Expected a Preview version code}
[[ "$version_code" =~ ^[1-9][0-9]*$ ]]
version_name="0.10.1-preview.$version_code"
tools="$ANDROID_HOME/build-tools/36.0.0"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# Refuse a stale prebuilt guest if the native source inputs have changed.
inputs=$(sha256sum firmware/pebbleos.patch tools/wearos/{build_emulator.py,build_guest.py,build_shared_display.py,prepare_firmware.sh,emulation-sources.json,native/shared_frame.c,qemu/android.patch} | sha256sum)
if [[ "${inputs%% *}" != 12b1c95cc576c2e63f0e22a0e51ad0e1febf288389dff947f72ffec4253d8822 ]]; then
  echo 'Native inputs changed. Build from source and update the reviewed Preview bundle.' >&2
  exit 1
fi

git archive HEAD wearos tools/wearos/bundle_watch.py | tar -x -C "$work"
project="$work/wearos"
main="$project/app/src/main"
find "$project" "$work/tools" -type f \( -name '*.java' -o -name '*.kt' -o -name '*.gradle' -o -name '*.xml' -o -name '*.py' \) \
  -exec sed -i -e 's/org\.pebbleos\.full/org.pebbleos.full.preview/g' \
    -e 's/Pebble Full/Pebble Preview/g' -e 's/PORT = 12344;/PORT = 12348;/' \
    -e 's/FULL_EMULATION ? 12345 : Wire.PORT/FULL_EMULATION ? 12349 : Wire.PORT/' {} +
sed -i '/^    compileSdk 36$/a\    buildToolsVersion "36.0.0"' "$project"/{app,phone}/build.gradle

for abi in arm64-v8a armeabi-v7a; do
  mkdir -p "$main/jniLibs/$abi"
  for library in libpebbleframe.so libpebbleqemu.so; do
    unzip -p "$source_apk" "lib/$abi/$library" > "$main/jniLibs/$abi/$library"
  done
done
unzip -q "$source_apk" assets/guest/{flash.bin,pebbleos.elf,keymaps/en-us,sha256.json} -d "$main"

# These two instrumentation suites also run on a plain JVM in the temporary checkout.
watch_tests=java/org/pebbleos/wear
mkdir -p "$project/app/src/test/$watch_tests"
cp "$project/app/src/androidTest/$watch_tests"/{MotionSamplingTest,MotionTrialTest}.java "$project/app/src/test/$watch_tests/"
printf "\ndependencies { testImplementation 'junit:junit:4.13.2' }\n" >> "$project/app/build.gradle"

"$project/gradlew" -p "$project" --no-daemon --build-cache --console=plain \
  "-PpebbleVersionName=$version_name" "-PpebbleVersionCode=$version_code" \
  :app:assembleRelease :phone:assembleRelease :app:compileDebugAndroidTestJavaWithJavac \
  :phone:testDebugUnitTest --rerun :app:testDebugUnitTest --rerun

python3 - "$project" <<'PY' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
from pathlib import Path
import sys
from xml.etree import ElementTree

for module, label in (("phone", "Phone"), ("app", "Watch")):
    results = Path(sys.argv[1]) / module / "build/test-results/testDebugUnitTest"
    suites = [ElementTree.parse(report).getroot() for report in results.glob("TEST-*.xml")]
    passed = sum(int(suite.get("tests")) - int(suite.get("skipped", "0")) for suite in suites)
    if not passed:
        raise SystemExit(f"No {module} JVM tests ran")
    print(f"- {label} JVM tests passed = {passed}")
PY

watch="$project/app/build/outputs/apk/release/app-release-unsigned.apk"
phone="$project/phone/build/outputs/apk/release/phone-release-unsigned.apk"
for apk in "$watch" "$phone"; do
  "$tools/aapt" dump badging "$apk" > "$work/badging"
  grep -F "name='org.pebbleos.full.preview' versionCode='$version_code' versionName='$version_name'" "$work/badging"
  unzip -tq "$apk"
done
for asset in lib/{arm64-v8a,armeabi-v7a}/libpebble{frame,qemu}.so assets/guest/{flash.bin,pebbleos.elf,keymaps/en-us,sha256.json}; do
  cmp <(unzip -p "$source_apk" "$asset") <(unzip -p "$watch" "$asset")
done

# Exercise the real update path with a disposable key. Only unsigned APKs leave the runner.
keytool -genkeypair -keystore "$work/test.p12" -storetype PKCS12 -storepass android \
  -alias preview-test -keyalg RSA -keysize 2048 -validity 1 -dname 'CN=CI Test'
sign_test_apk() {
  "$tools/zipalign" -P 16 -f 4 "$1" "$work/aligned.apk"
  "$tools/apksigner" sign --ks "$work/test.p12" --ks-pass pass:android --out "$2" "$work/aligned.apk"
  "$tools/apksigner" verify "$2"
}
sign_test_apk "$watch" "$work/watch.apk"
python3 "$work/tools/wearos/bundle_watch.py" --tools "$tools" --watch "$work/watch.apk" \
  --phone "$phone" --output "$work/bundle.apk"
sign_test_apk "$work/bundle.apk" "$work/phone.apk"
unzip -p "$work/phone.apk" assets/watch/pebble-watch.apk | cmp - "$work/watch.apk"

mkdir -p preview-output
cp "$watch" preview-output/watch-unsigned.apk
cp "$phone" preview-output/phone-unsigned.apk
(cd preview-output && sha256sum phone-unsigned.apk watch-unsigned.apk > SHA256SUMS.txt)
