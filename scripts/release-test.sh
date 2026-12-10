#!/usr/bin/env bash
# Tests release.sh, in both modes, in a scratch copy against fakes of gradlew and curl, and
# cut-release.sh --check in a scratch repository.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir -p "$tmp/stack/scripts" "$tmp/bin" "$tmp/runner"
cp "$here/release.sh" "$tmp/stack/scripts/"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$tmp/key.pem" 2>/dev/null
openssl pkey -in "$tmp/key.pem" -pubout -out "$tmp/pub.pem"

cat > "$tmp/stack/gradlew" <<'EOF'
#!/usr/bin/env bash
[ "$(cat "$ANDROID_UPLOAD_KEYSTORE_FILE")" = keystore-bytes ] || { echo "gradlew: wrong keystore" >&2; exit 1; }
[ -n "$(find "$ANDROID_UPLOAD_KEYSTORE_FILE" -perm 600)" ] || { echo "gradlew: keystore readable by others" >&2; exit 1; }
[ -z "${FAKE_GRADLE_FAIL:-}" ] || { echo "gradlew: build failed" >&2; exit 1; }
echo "$*" >> "$FAKE_DIR/gradle"
mkdir -p app/build/outputs/bundle/release app/build/outputs/apk/release
echo bundle-bytes > app/build/outputs/bundle/release/app-release.aab
[[ "$*" != *assembleRelease* ]] || echo apk-bytes > app/build/outputs/apk/release/app-release.apk
EOF

cat > "$tmp/bin/apksigner" <<'EOF'
#!/usr/bin/env bash
[ "$1" = verify ] && [ "$(cat "$2")" = apk-bytes ] && [ -z "${FAKE_UNSIGNED:-}" ]
EOF
cat > "$tmp/bin/aapt" <<'EOF'
#!/usr/bin/env bash
[ "$1 $2" = 'dump badging' ] && [ "$(cat "$3")" = apk-bytes ] || exit 1
echo "package: name='enterprises.legitimate.rabbitears' versionCode='7' versionName='1.0.7'"
if [ -n "${FAKE_DEBUGGABLE:-}" ]; then
    echo application-debuggable
fi
EOF

# Logs "<method> <url> <headers read from files> <body>" and answers as
# Google would, refusing a call without timeouts or with FAKE_FAIL in its URL.
cat > "$tmp/bin/curl" <<'EOF'
#!/usr/bin/env bash
case " $* " in *" --connect-timeout 30 --max-time 1800 "*) ;; *) echo "curl without timeouts: $*" >&2; exit 98 ;; esac
for a in "$@"; do
    case "$a" in *fake-access-token* | *PRIVATE* | *keystore-bytes* | *eyJ*) echo "credential in curl's arguments: $a" >&2; exit 99 ;; esac
done
method=GET url="" headers="" body=""
while [ $# -gt 0 ]; do
    case "$1" in
        -X) method="$2"; shift ;;
        -H) case "$2" in @*) headers="$headers$(cat "${2#@}")" ;; *) headers="$headers$2" ;; esac; shift ;;
        --json | --data | --data-binary) [ "$method" = GET ] && method=POST; body="$2"; shift ;;
        --data-urlencode) method=POST
            case "$2" in assertion@*) cat "${2#assertion@}" > "$FAKE_DIR/assertion" ;; esac; shift ;;
        --write-out | --connect-timeout | --max-time) shift ;;
        -*) ;;
        *) url="$1" ;;
    esac
    shift
done
echo "$method $url${headers:+ $headers}${body:+ $body}" >> "$FAKE_DIR/log"
case "$url" in
    *"${FAKE_FAIL:-none}"*) code=403 answer='{"error":{"message":"The caller does not have permission"}}' ;;
    */token) code=200 answer='{"access_token":"fake-access-token"}' ;;
    */edits) code=200 answer='{"id":"e1"}' ;;
    *uploadType=media*) code=200 answer='{"versionCode":7}' ;;
    */bundles) code=200 answer="${FAKE_BUNDLES:-{\}}" ;;
    *) code=200 answer='{}' ;;
esac
printf '%s\n%s' "$answer" "$code"
EOF
chmod +x "$tmp/stack/gradlew" "$tmp/bin/"*

account="$(jq -nc --rawfile key "$tmp/key.pem" '{client_email: "ci@example.iam.gserviceaccount.com", private_key: $key}')"
secrets=(
    ANDROID_UPLOAD_KEYSTORE="$(printf keystore-bytes | base64)"
    ANDROID_UPLOAD_KEYSTORE_PASSWORD=pass
    GOOGLE_PLAY_SERVICE_ACCOUNT_KEY="$(printf '%s' "$account" | base64)"
)
release() {
    rm -f "$tmp/log" "$tmp/gradle"
    env -u CI -u ANDROID_UPLOAD_KEYSTORE -u ANDROID_UPLOAD_KEYSTORE_PASSWORD -u GOOGLE_PLAY_SERVICE_ACCOUNT_KEY \
        PATH="$tmp/bin:$PATH" FAKE_DIR="$tmp" RUNNER_TEMP="$tmp/runner" \
        ANDROID_BUILD_TOOLS="$tmp/bin" GITHUB_REF_NAME=v1.20.7 "$@" "$tmp/stack/scripts/release.sh" "${MODE:-promote}" 2>&1
}

apk="$tmp/stack/build/rabbit-ears-android-v1.20.7.apk"

out="$(release "${secrets[@]}")" && fail "ran outside CI"
[[ "$out" == *"CI only"* ]] || fail "outside CI: $out"

for name in ANDROID_UPLOAD_KEYSTORE ANDROID_UPLOAD_KEYSTORE_PASSWORD GOOGLE_PLAY_SERVICE_ACCOUNT_KEY; do
    out="$(release CI=true "${secrets[@]}" "$name=")" && fail "ran without $name"
    [[ "$out" == *"repository secrets not set: $name" ]] || fail "without $name: $out"
    [ ! -e "$tmp/log" ] || fail "without $name, Google was called"
done
out="$(release CI=true)" && fail "ran without secrets"
[[ "$out" == *"not set: ANDROID_UPLOAD_KEYSTORE ANDROID_UPLOAD_KEYSTORE_PASSWORD GOOGLE_PLAY_SERVICE_ACCOUNT_KEY" ]] ||
    fail "without secrets: $out"

out="$(release CI=true "${secrets[@]}" GOOGLE_PLAY_SERVICE_ACCOUNT_KEY=bm90IGpzb24=)" && fail "ran with a bad key"
[[ "$out" == *"not a base64 service account JSON key"* ]] || fail "bad key: $out"

out="$(release CI=true "${secrets[@]}" GITHUB_REF_NAME=)" && fail "promoted without a tag"
[[ "$out" == *"GITHUB_REF_NAME is not set"* ]] || fail "without a tag: $out"

api=https://androidpublisher.googleapis.com
app=applications/enterprises.legitimate.rabbitears/edits
auth="Authorization: Bearer fake-access-token"
edit_url="$api/androidpublisher/v3/$app"
head="POST https://oauth2.googleapis.com/token
POST $edit_url $auth {}"
upload="POST $api/upload/androidpublisher/v3/$app/e1/bundles?uploadType=media ${auth}Content-Type: application/octet-stream @app/build/outputs/bundle/release/app-release.aab"
list="GET $edit_url/e1/bundles $auth"
commit="POST $edit_url/e1:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW $auth"
put() { echo "PUT $edit_url/e1/tracks/$1 $auth {\"releases\":[{\"versionCodes\":[\"7\"],\"status\":\"completed\"}]}"; }
expect() {
    [ "$(cat "$tmp/log")" = "$1" ] || fail "$2: requests were:
$(cat "$tmp/log")"
}

# A push to main sends only the bundle, to Internal testing.
rm -f "$apk"
out="$(MODE=upload release CI=true "${secrets[@]}" GITHUB_REF_NAME=)" || fail "upload: $out"
[[ "$out" == *"versionCode 7 is on Google Play's Internal testing track"* ]] || fail "upload said: $out"
[ "$(cat "$tmp/gradle")" = "--quiet --no-daemon --no-configuration-cache :app:bundleRelease" ] ||
    fail "upload built: $(cat "$tmp/gradle")"
[ ! -e "$apk" ] || fail "an upload staged an APK"
[ ! -e "$tmp/runner/upload.keystore" ] || fail "the keystore outlived the upload"
expect "$head
$upload
$(put internal)
$commit" "upload"

# A tag whose versionCode Play holds promotes it to Closed testing, uploading nothing.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":6},{"versionCode":7}]}')" ||
    fail "promote: $out"
[[ "$out" == *"versionCode 7 is on Google Play's Closed testing track"* ]] || fail "promote said: $out"
[ "$(cat "$tmp/gradle")" = "--quiet --no-daemon --no-configuration-cache :app:bundleRelease :app:assembleRelease" ] ||
    fail "promote built: $(cat "$tmp/gradle")"
[ "$(cat "$apk")" = apk-bytes ] || fail "the verified APK was not staged"
[ ! -e "$tmp/runner/upload.keystore" ] || fail "the keystore outlived the promotion"
expect "$head
$list
$(put alpha)
$commit" "promote"

# A tag whose versionCode Play lacks sends the bundle once, then promotes it.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":6}]}')" || fail "missing: $out"
[[ "$out" == *"versionCode 7 is on Google Play's Closed testing track"* ]] || fail "missing said: $out"
expect "$head
$list
$upload
$(put alpha)
$commit" "missing"
out="$(release CI=true "${secrets[@]}")" || fail "no bundles: $out"
expect "$head
$list
$upload
$(put alpha)
$commit" "no bundles on Play"

# The assertion Google checks: RS256 over header.claims by the account's key.
b64url_decode() {
    local s
    s="$(tr '_-' '/+')"
    while [ $((${#s} % 4)) -ne 0 ]; do s="$s="; done
    printf '%s' "$s" | base64 --decode
}
IFS=. read -r header claims signature <<< "$(cat "$tmp/assertion")"
printf '%s' "$signature" | b64url_decode > "$tmp/signature"
printf '%s' "$header.$claims" | openssl dgst -sha256 -verify "$tmp/pub.pem" -signature "$tmp/signature" >/dev/null ||
    fail "the assertion's signature does not verify"
[ "$(printf '%s' "$header" | b64url_decode | jq -c .)" = '{"alg":"RS256","typ":"JWT"}' ] || fail "header"
printf '%s' "$claims" | b64url_decode | jq -e '.iss == "ci@example.iam.gserviceaccount.com"
    and .scope == "https://www.googleapis.com/auth/androidpublisher"
    and .aud == "https://oauth2.googleapis.com/token" and .exp - .iat == 3600' >/dev/null ||
    fail "claims: $(printf '%s' "$claims" | b64url_decode)"

out="$(release CI=true "${secrets[@]}" FAKE_FAIL=/tracks/alpha)" && fail "a refused alpha track passed"
[[ "$out" == *"answered HTTP 403: "*"The caller does not have permission"* ]] || fail "refused alpha: $out"
out="$(release CI=true "${secrets[@]}" FAKE_FAIL=:commit)" && fail "a refused commit passed"
[[ "$out" == *"answered HTTP 403: "*"The caller does not have permission"* ]] || fail "refused commit: $out"
[ ! -e "$tmp/runner/upload.keystore" ] || fail "the keystore outlived a failed release"
[ "$(cat "$apk")" = apk-bytes ] || fail "the Play refusal withheld the APK"

out="$(release CI=true "${secrets[@]}" FAKE_FAIL=/token)" && fail "a refused token passed"
[ "$(cat "$apk")" = apk-bytes ] || fail "the token refusal withheld the APK"

for fault in FAKE_UNSIGNED FAKE_DEBUGGABLE; do
    out="$(release CI=true "${secrets[@]}" "$fault=1")" && fail "$fault passed"
    [ ! -e "$apk" ] || fail "$fault left an APK ready to publish"
    [ ! -e "$tmp/log" ] || fail "$fault reached Google"
done

out="$(release CI=true "${secrets[@]}" FAKE_GRADLE_FAIL=1)" && fail "a failed build passed"
[[ "$out" == *"gradlew: build failed"* ]] || fail "failed build: $out"
[ ! -e "$tmp/runner/upload.keystore" ] || fail "the keystore outlived a failed build"
[ ! -e "$tmp/log" ] || fail "a failed build reached Google"
[ ! -e "$apk" ] || fail "a failed build left an APK ready to publish"

echo "release.sh: all checks passed"

# cut-release.sh --check passes v<M.m>.<commit count of HEAD> and nothing else.
mkdir -p "$tmp/repo/scripts" "$tmp/repo/app"
cp "$here/cut-release.sh" "$tmp/repo/scripts/"
# shellcheck disable=SC2016 # $versionCode is Kotlin's, not the shell's
printf '        versionName = "1.20.$versionCode"\n' > "$tmp/repo/app/build.gradle.kts"
git -C "$tmp/repo" init --quiet
git -C "$tmp/repo" add .
for n in 1 2 3; do
    git -C "$tmp/repo" -c user.name=t -c user.email=t@example.com commit --quiet --allow-empty -m "t$n"
done
check() { "$tmp/repo/scripts/cut-release.sh" --check "$1" >/dev/null 2>&1; }
check v1.20.3 || fail "v1.20.3 refused on the third commit of a tree stating 1.20"
for tag in v1.20.4 v1.20.2 1.20.3 android-v1.20.3 v1.20 v1.21.3; do
    check "$tag" && fail "$tag passed on the third commit of a tree stating 1.20"
done
git clone --quiet --depth 1 "file://$tmp/repo" "$tmp/shallow"
out="$("$tmp/shallow/scripts/cut-release.sh" --check v1.20.1 2>&1)" && fail "a shallow clone passed --check"
[[ "$out" == *"shallow"* ]] || fail "shallow clone: $out"
echo "cut-release.sh: all checks passed"
