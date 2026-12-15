#!/usr/bin/env bash
# Tests release.sh, in both modes, in a scratch copy against fakes of gradlew and curl, and
# cut-release.sh --check in a scratch repository.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir -p "$tmp/stack/scripts" "$tmp/bin" "$tmp/runner" "$tmp/stack/screenshots/phone" "$tmp/stack/screenshots/tablet" \
    "$tmp/stack/screenshots/tv" "$tmp/stack/assets/google-play"
cp "$here/release.sh" "$here/play-api.sh" "$here/store-listing.sh" "$here/whats-new.sh" "$tmp/stack/scripts/"
for n in 1 2; do echo "phone $n" > "$tmp/stack/screenshots/phone/0$n-x.png"; done
echo "tablet 1" > "$tmp/stack/screenshots/tablet/01-x.png"
echo "tv 1" > "$tmp/stack/screenshots/tv/01-x.png"
echo "banner" > "$tmp/stack/assets/google-play/tv-banner.png"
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
# The listing holds the stack's own images, except an image type named in
# FAKE_STALE, which holds none.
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
    *:commit*) if [ -n "${FAKE_REVIEW:-}" ]; then code=400 answer='{"error":{"code":400,"message":"You already have changes in review.","status":"FAILED_PRECONDITION","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"'"$FAKE_REVIEW"'"}]}}'
        else code=200 answer='{}'; fi ;;
    */token) code=200 answer='{"access_token":"fake-access-token"}' ;;
    */edits) code=200 answer='{"id":"e1"}' ;;
    */listings/*uploadType=media*) code=200 answer="{\"image\":{\"sha256\":\"$(openssl dgst -sha256 -r "${body#@}" | cut -d' ' -f1)\"}}" ;;
    */listings/en-US/*) code=200 type="${url##*/}" answer='{}'
        if [ "$method" = GET ] && [ "$type" != "${FAKE_STALE:-}" ]; then
            case "$type" in
                phoneScreenshots) glob=screenshots/phone/*.png ;; tenInchScreenshots) glob=screenshots/tablet/*.png ;;
                tvScreenshots) glob=screenshots/tv/*.png ;; tvBanner) glob=assets/google-play/tv-banner.png ;;
            esac
            # shellcheck disable=SC2086 # $glob is meant to expand
            answer="$(for f in $glob; do openssl dgst -sha256 -r "$f" | cut -d' ' -f1; done |
                jq -Rnc '{images: [inputs | {sha256: .}]}')"
        fi ;;
    *uploadType=media*) code=200 answer='{"versionCode":7}' ;;
    */bundles) code=200 answer="${FAKE_BUNDLES:-{\}}" ;;
    */tracks/alpha) code=200 answer="${FAKE_TRACK:-}"
        [ -n "$answer" ] || answer='{"track":"alpha","releases":[{"versionCodes":["5"],"status":"completed"}]}' ;;
    *) code=200 answer='{}' ;;
esac
printf '%s\n%s' "$answer" "$code"
EOF
chmod +x "$tmp/stack/gradlew" "$tmp/bin/"*

# The stack is a repository whose v<M.m>.<versionCode> tags hold the changelog
# What's New is read from: (tag, changelog) pairs, oldest first.
day() { jq -nc --arg date "$1" '{date: $date, changes: $ARGS.positional}' --args "${@:2}"; }
long() { printf "%${1}s" | tr ' ' "$2"; }
first="$(day 2026-01-01 First)" second="$(day 2026-02-01 Second)" third="$(day 2026-03-01 "Third a" "Third b")"
stack_git() { git -C "$tmp/stack" -c user.name=t -c user.email=t@example.com "$@"; }
git -C "$tmp/stack" init --quiet
for pair in "v1.20.5|[$first]" "v1.20.7|[$third,$second,$first]" \
    "v1.20.9|[$(day 2026-04-03 "$(long 240 a)"),$(day 2026-04-02 "$(long 240 b)"),$(day 2026-04-01 "$(long 240 c)"),$(day 2026-03-02 small)]" \
    "v1.20.11|[$(day 2026-05-01 "$(long 499 x)"),$second]" \
    "v1.20.13|[$(day 2026-03-01 "Third a" "Third b" "Third c"),$second,$first]" \
    "v1.20.15|[$(day 2026-04-01 Fourth),$(day 2026-03-01 "Third a" "Third b" "Third c"),$second,$first]" \
    "v1.20.17|[$(day 2026-03-01 "Third a" "Third b" "$(long 480 z)"),$second,$first]" \
    "v1.20.19|[$(day 2026-03-01 "Third a" "Third b" "$(long 499 y)"),$second,$first]"; do
    printf '%s\n' "${pair#*|}" > "$tmp/stack/changelog-android.json"
    stack_git add changelog-android.json
    stack_git commit --quiet -m "${pair%%|*}"
    stack_git tag "${pair%%|*}"
done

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
track="GET $edit_url/e1/tracks/alpha $auth"
listing="$(for type in phoneScreenshots tenInchScreenshots tvScreenshots tvBanner; do
    echo "GET $edit_url/e1/listings/en-US/$type $auth"; done)"
put() { echo "PUT $edit_url/e1/tracks/internal $auth {\"releases\":[{\"versionCodes\":[\"7\"],\"status\":\"completed\"}]}"; }
put_alpha() {
    echo "PUT $edit_url/e1/tracks/alpha $auth $(jq -nc --arg text "${1:-$notes}" '{releases: [{versionCodes: ["7"],
        status: "completed", releaseNotes: [{language: "en-US", text: $text}]}]}')"
}
# The days newer than v1.20.5's newest, v1.20.5 being versionCode 5 on Closed testing.
notes="· Third a
· Third b
· Second"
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
$(put)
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
$track
$list
$(put_alpha)
$listing
$commit" "promote"

# A tag whose versionCode Play lacks sends the bundle once, then promotes it.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":6}]}')" || fail "missing: $out"
[[ "$out" == *"versionCode 7 is on Google Play's Closed testing track"* ]] || fail "missing said: $out"
expect "$head
$track
$list
$upload
$(put_alpha)
$listing
$commit" "missing"
out="$(release CI=true "${secrets[@]}")" || fail "no bundles: $out"
expect "$head
$track
$list
$upload
$(put_alpha)
$listing
$commit" "no bundles on Play"

# Changed screenshots are replaced in the release's own edit, before its one commit.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="{\"bundles\":[{\"versionCode\":7}]}" FAKE_STALE=tenInchScreenshots)" ||
    fail "stale listing: $out"
[[ "$out" == *"tenInchScreenshots: 0 live images become 1"* ]] || fail "stale listing said: $out"
if [ "$(grep -c -e '^POST .*:commit' "$tmp/log")" != 1 ] || [ "$(tail -1 "$tmp/log")" != "$commit" ] ||
    ! grep -q "^DELETE $edit_url/e1/listings/en-US/tenInchScreenshots " "$tmp/log" ||
    ! grep -q "^POST $api/upload/androidpublisher/v3/$app/e1/listings/en-US/tenInchScreenshots?uploadType=media " "$tmp/log"; then
    fail "stale listing: requests were:
$(cat "$tmp/log")"
fi

# What's New takes every day when Closed testing holds nothing yet.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":7}]}' FAKE_TRACK='{"track":"alpha"}')" ||
    fail "empty track: $out"
expect "$head
$track
$list
$(put_alpha "$notes
· First")
$listing
$commit" "empty track"

# Whole days up to Play's 500 characters: an overflowing day ends the text,
# even when an older day would fit.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":7}]}' GITHUB_REF_NAME=v1.20.9)" ||
    fail "limit: $out"
[[ "$(grep '^PUT' "$tmp/log")" == "$(put_alpha "· $(long 240 a)
· $(long 240 b)")" ]] || fail "limit: requests were:
$(cat "$tmp/log")"

refused() {
    local env=("$1") want="$2" label="$3"
    out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":7}]}' "${env[@]}" "${@:4}")" && fail "$label passed"
    [[ "$out" == *"$want"* ]] || fail "$label: $out"
    ! grep -q -e '^PUT' -e ':commit' "$tmp/log" || fail "$label reached the track or committed"
}
refused GITHUB_REF_NAME=v1.20.11 "the newest day in changelog-android.json, 2026-05-01, is 501 characters; Play allows 500" "an oversized day"
refused FAKE_TRACK='{"releases":[{"versionCodes":["7"],"status":"completed"}]}' \
    "changelog-android.json has no entry newer than 2026-03-01, the newest at v1.20.7, nor a new note on that day" \
    "no new entry"
refused FAKE_TRACK='{"releases":[{"versionCodes":["6"],"status":"completed"}]}' \
    "Closed testing holds versionCode 6, which neither a v*.*.6 tag nor commit 6 of v1.20.7 names" \
    "a versionCode of no tag or commit"

# A second release on the day Closed testing already holds carries that day's
# notes it lacks, with any newer day above them.
held7='{"bundles":[{"versionCode":7}]}' track7='{"releases":[{"versionCodes":["7"],"status":"completed"}]}'
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="$held7" FAKE_TRACK="$track7" GITHUB_REF_NAME=v1.20.13)" ||
    fail "same day: $out"
[[ "$(grep '^PUT' "$tmp/log")" == "$(put_alpha "· Third c")" ]] || fail "same day: requests were:
$(cat "$tmp/log")"
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="$held7" FAKE_TRACK="$track7" GITHUB_REF_NAME=v1.20.15)" ||
    fail "newer day and same day: $out"
[[ "$(grep '^PUT' "$tmp/log")" == "$(put_alpha "· Fourth
· Third c")" ]] || fail "newer day and same day: requests were:
$(cat "$tmp/log")"
# The limit counts what the release publishes of the day, not the notes Play already shows.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="$held7" FAKE_TRACK="$track7" GITHUB_REF_NAME=v1.20.17)" ||
    fail "same day under the limit: $out"
[[ "$(grep '^PUT' "$tmp/log")" == "$(put_alpha "· $(long 480 z)")" ]] || fail "same day under the limit: requests were:
$(cat "$tmp/log")"
refused GITHUB_REF_NAME=v1.20.19 "the newest day in changelog-android.json, 2026-03-01, is 501 characters; Play allows 500" \
    "an oversized same-day addition" FAKE_TRACK="$track7"

# A versionCode promoted by hand has no tag; it is the count of its commit, the
# first here, whose newest day is 2026-01-01.
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES='{"bundles":[{"versionCode":7}]}' \
    FAKE_TRACK='{"releases":[{"versionCodes":["1"],"status":"completed"}]}')" || fail "untagged: $out"
expect "$head
$track
$list
$(put_alpha)
$listing
$commit" "an untagged versionCode"
refused FAKE_TRACK='{"releases":[{"versionCodes":["2"],"status":"completed"}]}' \
    "changelog-android.json has no entry newer than 2026-03-01" "an untagged versionCode with no new entry"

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
out="$(release CI=true "${secrets[@]}" FAKE_FAIL=/tracks/alpha)" && fail "a refused alpha track passed"
! grep -q '^PUT' "$tmp/log" || fail "a refused track read went on to the track"
out="$(release CI=true "${secrets[@]}" FAKE_FAIL=:commit)" && fail "a refused commit passed"
[[ "$out" == *"answered HTTP 403: "*"The caller does not have permission"* ]] || fail "refused commit: $out"
[ ! -e "$tmp/runner/upload.keystore" ] || fail "the keystore outlived a failed release"
[ "$(cat "$apk")" = apk-bytes ] || fail "a refused commit left no staged APK"

out="$(release CI=true "${secrets[@]}" FAKE_FAIL=/token)" && fail "a refused token passed"
[ "$(cat "$apk")" = apk-bytes ] || fail "a refused token left no staged APK"

# Changes already in review: the commit's refusal is tolerated, the edit is
# deleted, the APK stays staged. Another 400 on the commit still fails.
delete="DELETE $edit_url/e1 $auth"
rm -f "$apk"
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="$held7" FAKE_REVIEW=CHANGES_ALREADY_IN_REVIEW)" ||
    fail "in review: $out"
[[ "$out" == *"::warning::Closed testing was not updated because Play has changes in review; the next tag promotes."* ]] ||
    fail "in review said: $out"
[[ "$out" != *"is on Google Play"* ]] || fail "in review claimed the track was updated: $out"
[ "$(cat "$apk")" = apk-bytes ] || fail "in review left no staged APK"
expect "$head
$track
$list
$(put_alpha)
$listing
$commit
$delete" "in review"
rm -f "$apk"
out="$(release CI=true "${secrets[@]}" FAKE_BUNDLES="$held7" FAKE_REVIEW=SOMETHING_ELSE)" && fail "another 400 passed"
[[ "$out" == *"answered HTTP 400"* ]] || fail "another 400: $out"
[ "$(cat "$apk")" = apk-bytes ] || fail "another 400 left no staged APK"
! grep -q '^DELETE' "$tmp/log" || fail "another 400 deleted the edit"

out="$(MODE=upload release CI=true "${secrets[@]}" GITHUB_REF_NAME= FAKE_REVIEW=CHANGES_ALREADY_IN_REVIEW)" ||
    fail "upload in review: $out"
[[ "$out" == *"::warning::Internal testing was not updated because Play has changes in review; the next push to main uploads."* ]] ||
    fail "upload in review said: $out"
expect "$head
$upload
$(put)
$commit
$delete" "upload in review"
out="$(MODE=upload release CI=true "${secrets[@]}" GITHUB_REF_NAME= FAKE_REVIEW=SOMETHING_ELSE)" && fail "upload: another 400 passed"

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

# cut-release.sh: a change to the release notes alone is ready to tag; one to
# neither the App Bundle nor the notes is not.
git -C "$tmp/repo" branch --quiet -M main
git -C "$tmp/repo" tag v1.20.3
git clone --quiet "file://$tmp/repo" "$tmp/work"
commit() { echo "$2" > "$tmp/repo/$1"; git -C "$tmp/repo" add "$1"; git -C "$tmp/repo" -c user.name=t -c user.email=t@example.com commit --quiet -m "$1"; }
state() { "$tmp/work/scripts/cut-release.sh" 2>&1; }
commit README.md docs
[[ "$(state)" == *"nothing in the App Bundle has changed"* ]] || fail "a README change was ready: $(state)"
commit changelog-android.json '[]'
[[ "$(state)" == *"is ready: v1.20.5"* ]] || fail "a release-notes change was not ready: $(state)"
echo "cut-release.sh: all checks passed"
