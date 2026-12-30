#!/usr/bin/env bash
set -euo pipefail
umask 077
export -n PREVIEW_KEYSTORE_BASE64 PREVIEW_KEYSTORE_PASSWORD

unsigned=${1:?Expected the unsigned APK directory}
version_code=${2:?Expected a Preview version code}
[[ "$version_code" =~ ^[1-9][0-9]*$ ]]
tools="$ANDROID_HOME/build-tools/36.0.0"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
keystore="$work/preview.p12"
preview_certificate=af6855419540c2f907cd6c2f8730a6f07515c14c9f59357498b395670bc3889a

if [[ -z "${PREVIEW_KEYSTORE_BASE64:-}" && -z "${PREVIEW_KEYSTORE_PASSWORD:-}" ]]; then
  echo "::warning::Preview secrets are missing. Testing with a disposable key only."
  PREVIEW_KEYSTORE_PASSWORD=android
  keytool -genkeypair -keystore "$keystore" -storetype PKCS12 -storepass android \
    -alias preview-test -keyalg RSA -keysize 2048 -validity 1 -dname 'CN=CI Test'
  expected_certificate=$(keytool -exportcert -keystore "$keystore" -storepass android \
    -alias preview-test | sha256sum | cut -d ' ' -f 1)
else
  : "${PREVIEW_KEYSTORE_BASE64:?Missing PREVIEW_KEYSTORE_BASE64}"
  : "${PREVIEW_KEYSTORE_PASSWORD:?Missing PREVIEW_KEYSTORE_PASSWORD}"
  printf '%s' "$PREVIEW_KEYSTORE_BASE64" | tr -d '[:space:]' | base64 --decode > "$keystore"
  expected_certificate="$preview_certificate"
fi
unset PREVIEW_KEYSTORE_BASE64

sign_and_verify() {
  local input="$1" output="$2" signer
  "$tools/zipalign" -P 16 -f 4 "$input" "$work/aligned.apk"
  PREVIEW_KEYSTORE_PASSWORD="$PREVIEW_KEYSTORE_PASSWORD" "$tools/apksigner" sign \
    --ks "$keystore" --ks-type PKCS12 --ks-pass env:PREVIEW_KEYSTORE_PASSWORD \
    --out "$output" "$work/aligned.apk"
  "$tools/apksigner" verify --print-certs "$output" > "$work/signers.txt"
  signer=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: //p' "$work/signers.txt")
  if [[ "$signer" != "$expected_certificate" ]]; then
    echo 'Unexpected signing certificate. Refusing to publish the update.' >&2
    exit 1
  fi
  "$tools/zipalign" -c -P 16 4 "$output"
}

for device in watch phone; do
  "$tools/aapt" dump badging "$unsigned/$device-unsigned.apk" > "$work/badging"
  grep -Fq "name='org.pebbleos.full.preview' versionCode='$version_code' versionName='0.10.1-preview.$version_code'" "$work/badging"
done

sign_and_verify "$unsigned/watch-unsigned.apk" "$work/watch.apk"
sed 's/org\.pebbleos\.full/org.pebbleos.full.preview/g' tools/wearos/bundle_watch.py > "$work/bundle_watch.py"
python3 -I "$work/bundle_watch.py" --tools "$tools" --watch "$work/watch.apk" \
  --phone "$unsigned/phone-unsigned.apk" --output "$work/bundle.apk"
sign_and_verify "$work/bundle.apk" "$work/phone.apk"
unset PREVIEW_KEYSTORE_PASSWORD
rm -f "$keystore"
unzip -p "$work/phone.apk" assets/watch/pebble-watch.apk | cmp - "$work/watch.apk"

if [[ "$expected_certificate" == "$preview_certificate" ]]; then
  output="Pebble-Preview-$version_code-phone.apk"
  mv "$work/phone.apk" "$output"
  sha256sum "$output"
  echo "apk=$output" >> "${GITHUB_OUTPUT:-/dev/null}"
else
  echo "Test signing and bundling passed. No installable update was published." | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
fi
