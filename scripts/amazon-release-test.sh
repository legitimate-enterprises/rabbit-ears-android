#!/usr/bin/env bash
# Tests amazon-release.sh, in both modes, in a scratch copy against a fake of curl.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

stack="$tmp/stack"
mkdir -p "$stack/scripts" "$tmp/bin" "$stack/build" "$stack/screenshots/phone" "$stack/screenshots/tablet" "$stack/screenshots/tv"
cp "$here/amazon-release.sh" "$here/amazon-api.sh" "$here/whats-new.sh" "$stack/scripts/"
echo "phone" > "$stack/screenshots/phone/01-home.png"
echo "tablet 1" > "$stack/screenshots/tablet/01-home.png"
echo "tablet 2" > "$stack/screenshots/tablet/02-movie.png"
echo "tv 1" > "$stack/screenshots/tv/01-home.png"
echo "tv 2" > "$stack/screenshots/tv/02-movie.png"
apk="$stack/build/rabbit-ears-android-v1.20.7.apk"
echo apk-bytes > "$apk"

# Logs "<method> <url> [If-Match: <etag>] [fileName: <name>] [body]" and answers as Amazon would:
# a write whose If-Match is not the ETag of the resource it changes is refused
# with 412, and one without credentials, timeouts or the token's form fields is
# refused outright. FAKE_FAIL names a URL fragment that answers 500.
cat > "$tmp/bin/curl" <<'EOF'
#!/usr/bin/env bash
case " $* " in *" --connect-timeout 30 --max-time 1800 "*) ;; *) echo "curl without timeouts: $*" >&2; exit 98 ;; esac
for a in "$@"; do
    case "$a" in *fake-client-id* | *fake-secret* | *fake-access-token*) echo "credential in curl's arguments: $a" >&2; exit 99 ;; esac
done
method=GET url="" match="" name="" auth="" body="" form=""
while [ $# -gt 0 ]; do
    case "$1" in
        -X) method="$2"; shift ;;
        -H) h="$2"
            case "$h" in @*) h="$(cat "${h#@}")" ;; esac
            case "$h" in
                "If-Match: "*) match="${h#If-Match: }" ;;
                "fileName: "*) name="${h#fileName: }" ;;
                "Authorization: Bearer fake-access-token") auth=1 ;;
                "Content-Type: "*) ;;
                *) echo "unexpected header: $h" >&2; exit 97 ;;
            esac
            shift ;;
        --json | --data | --data-binary) [ "$method" = GET ] && method=POST; body="$2"; shift ;;
        --data-urlencode) method=POST
            case "$2" in *@*) form="$form${2%%@*}=$(cat "${2#*@}") " ;; *) form="$form$2 " ;; esac
            shift ;;
        --write-out | --connect-timeout | --max-time) shift ;;
        -*) ;;
        *) url="$1" ;;
    esac
    shift
done
if [ "$url" = https://api.amazon.com/auth/o2/token ]; then
    echo "$method $url" >> "$FAKE_DIR/log"
    echo "$form" > "$FAKE_DIR/token-request"
    printf '{"access_token":"fake-access-token","expires_in":3600}\n\n200'
    exit 0
fi
[ -n "$auth" ] || { echo "no credentials: $method $url" >&2; exit 96; }
echo "$method $url${match:+ If-Match: $match}${name:+ fileName: $name}${body:+ $body}" >> "$FAKE_DIR/log"

base=https://developer.amazon.com/api/appstore/v1/applications/enterprises.legitimate.rabbitears/edits
path="${url#"$base"}"
resource="${path%/replace}" resource="${resource%/upload}" resource="${resource%/commit}"
etag=""
case "$resource" in
    /e1) etag='"edit-etag"' ;;
    /e1/apks/A1) etag='"apk-etag"' ;;
    /e1/listings/en-US) etag='"listing-etag"' ;;
    /e1/listings/en-US/*) etag="\"img-etag-${resource##*/}\"" ;;
esac
code=200 answer='{}' tag="$etag"
default_live='{"id":"live1","status":"LIVE"}'
default_apks='[{"versionCode":5,"id":"A1","name":"APK1"},{"versionCode":90,"id":"STAGING_V1","name":"VPKG1"}]'
case "$method $path" in
    "GET ") answer="${FAKE_ACTIVE:-}"; code="${FAKE_ACTIVE_CODE:-200}" ;;
    "POST ") answer='{"id":"e1","status":"DRAFT"}' ;;
    "GET /previous") answer="${FAKE_LIVE:-$default_live}" ;;
    "GET /live1/apks") answer="${FAKE_LIVE_APKS:-}"; code="${FAKE_LIVE_APKS_CODE:-403}"
        [ -n "$answer" ] || answer='{"message":"operation_not_allowed: Operation not permitted on first version of an app"}' ;;
    "GET /"*/apks) answer="${FAKE_APKS:-$default_apks}" ;;
    "GET /e1/listings/en-US") answer='{"language":"en-US","title":"Rabbit Ears","fullDescription":"Full","shortDescription":"Short","recentChanges":"old","featureBullets":["a","b"],"keywords":["k"]}' ;;
    "GET /e1/listings/en-US/"*) answer='{"images":[{"id":"i1"}]}' ;;
    "POST /e1/validate") [ -z "${FAKE_VALIDATE:-}" ] || { code=403 answer='{"errors":["title too long"]}'; } ;;
    "POST /e1/commit") [ -z "${FAKE_COMMIT:-}" ] || { code="$FAKE_COMMIT" answer='{"message":"app is in review"}'; } ;;
esac
case "$method" in
    PUT | DELETE | POST)
        case "$path" in /e1/validate | "") ;; *)
            [ "$match" = "$etag" ] || { code=412 answer='{"message":"If-Match does not match"}'; } ;;
        esac ;;
esac
case "$url" in *"${FAKE_FAIL:-none}"*) code=500 answer='{"message":"server error"}' ;; esac
printf '%s\n%s\n%s' "$answer" "$tag" "$code"
EOF
chmod +x "$tmp/bin/curl"

# v1.20.5 is on Amazon, as on Closed testing in release-test.sh.
day() { jq -nc --arg date "$1" '{date: $date, changes: $ARGS.positional}' --args "${@:2}"; }
long() { printf "%${1}s" | tr ' ' "$2"; }
first="$(day 2026-01-01 First)" second="$(day 2026-02-01 Second)" third="$(day 2026-03-01 "Third a" "Third b")"
stack_git() { git -C "$stack" -c user.name=t -c user.email=t@example.com "$@"; }
git -C "$stack" init --quiet
for pair in "v1.20.5|[$first]" "v1.20.7|[$third,$second,$first]" \
    "v1.20.9|[$(day 2026-04-02 "$(long 2500 b)"),$(day 2026-04-01 "$(long 2500 c)"),$first]" \
    "v1.20.11|[$(day 2026-05-01 "$(long 3999 x)"),$first]"; do
    printf '%s\n' "${pair#*|}" > "$stack/changelog-android.json"
    stack_git add changelog-android.json
    stack_git commit --quiet -m "${pair%%|*}"
    stack_git tag "${pair%%|*}"
done

amazon() {
    local mode="$1"
    shift
    rm -f "$tmp/log"
    # $mode is a mode and its argument, to split.
    # shellcheck disable=SC2086
    env -u CI -u AMAZON_APPSTORE_CLIENT_ID -u AMAZON_APPSTORE_CLIENT_SECRET \
        PATH="$tmp/bin:$PATH" FAKE_DIR="$tmp" GITHUB_REF_NAME=v1.20.7 "$@" \
        "$stack/scripts/amazon-release.sh" $mode 2>&1
}
secrets=(AMAZON_APPSTORE_CLIENT_ID=fake-client-id AMAZON_APPSTORE_CLIENT_SECRET=fake-secret)
submit() { amazon "submit $apk" CI=true "${secrets[@]}" "$@"; }

edits=https://developer.amazon.com/api/appstore/v1/applications/enterprises.legitimate.rabbitears/edits
token="POST https://api.amazon.com/auth/o2/token"
expect() {
    [ "$(cat "$tmp/log")" = "$1" ] || fail "$2: requests were:
$(cat "$tmp/log")"
}
no_writes() {
    ! grep -v -e '^GET ' -e "^$token\$" "$tmp/log" || fail "$1 wrote"
}

out="$(amazon "submit $apk" "${secrets[@]}")" && fail "ran outside CI"
[[ "$out" == *"CI only"* ]] || fail "outside CI: $out"
for name in AMAZON_APPSTORE_CLIENT_ID AMAZON_APPSTORE_CLIENT_SECRET; do
    out="$(submit "$name=")" && fail "ran without $name"
    [[ "$out" == *"repository secrets not set: $name" ]] || fail "without $name: $out"
    [ ! -e "$tmp/log" ] || fail "without $name, Amazon was called"
done
out="$(amazon "submit $apk" CI=true)" && fail "ran without secrets"
[[ "$out" == *"not set: AMAZON_APPSTORE_CLIENT_ID AMAZON_APPSTORE_CLIENT_SECRET" ]] || fail "without secrets: $out"
out="$(amazon status)" && fail "status ran without secrets"
[[ "$out" == *"not set: AMAZON_APPSTORE_CLIENT_ID AMAZON_APPSTORE_CLIENT_SECRET" ]] || fail "status without secrets: $out"
out="$(submit GITHUB_REF_NAME=)" && fail "ran without a tag"
[[ "$out" == *"GITHUB_REF_NAME is not a v<M.m>.<versionCode> tag"* ]] || fail "without a tag: $out"
out="$(submit GITHUB_REF_NAME=main)" && fail "ran on a branch"
out="$(amazon "submit $tmp/missing.apk" CI=true "${secrets[@]}")" && fail "ran without an APK"
[[ "$out" == *"missing.apk is not a file"* ]] || fail "without an APK: $out"
out="$(amazon submit CI=true "${secrets[@]}")" && fail "ran without an APK argument"
[ ! -e "$tmp/log" ] || fail "a refused run called Amazon"

# An edit this run did not create is left alone, in review or as a draft.
out="$(submit 'FAKE_ACTIVE={"id":"eA","status":"REVIEW"}')" || fail "in review: $out"
[[ "$out" == *"::warning::Amazon has an edit in review (eA), so Fire OS v1.20.7 was not submitted"* ]] || fail "in review said: $out"
expect "$token
GET $edits" "in review"
out="$(submit 'FAKE_ACTIVE={"id":"eA","status":"DRAFT"}')" || fail "draft: $out"
[[ "$out" == *"::warning::Amazon has an open DRAFT edit (eA), such as a Vega submission started by hand, so Fire OS v1.20.7 was not submitted"* ]] ||
    fail "draft said: $out"
expect "$token
GET $edits" "draft"
# Nothing open is an empty body, or a 404, or a body without an id.
for none in "FAKE_ACTIVE_CODE=404" "FAKE_ACTIVE={}"; do
    out="$(submit "$none" FAKE_APKS='[{"versionCode":9,"id":"A1","name":"APK1"}]')" || fail "$none: $out"
    grep -q "^POST $edits\$" "$tmp/log" || fail "$none did not create an edit"
done

# Amazon already holding the versionCode, or a later one, deletes the edit and skips.
for held in 7 9; do
    out="$(submit FAKE_APKS="[{\"versionCode\":$held,\"id\":\"A1\",\"name\":\"APK1\"},{\"versionCode\":90,\"id\":\"STAGING_V1\",\"name\":\"VPKG1\"}]")" ||
        fail "held $held: $out"
    [[ "$out" == *"::warning::Amazon already holds versionCode $held, so Fire OS v1.20.7 was not submitted"* ]] || fail "held $held said: $out"
    expect "$token
GET $edits
POST $edits
GET $edits/e1/apks
GET $edits/e1
DELETE $edits/e1 If-Match: \"edit-etag\"" "held $held"
done
# Only a VPKG entry or two Fire OS entries is no single Fire OS APK.
for apks in '[{"versionCode":90,"id":"STAGING_V1","name":"VPKG1"}]' \
    '[{"versionCode":4,"id":"A0","name":"APK1"},{"versionCode":5,"id":"A1","name":"APK2"}]'; do
    out="$(submit FAKE_APKS="$apks")" && fail "passed with $apks"
    [[ "$out" == *"not one"* ]] || fail "apks $apks: $out"
    grep -q "^DELETE $edits/e1 " "$tmp/log" || fail "apks $apks left the edit"
    ! grep -q -e 'PUT' -e commit "$tmp/log" || fail "apks $apks went on"
done

# The release: replace the APK, the notes and both screenshot sets in one edit,
# each write guarded by the ETag of the resource it changes; commit last.
notes="· Third a
· Third b
· Second"
listing="$(jq -nc --arg notes "$notes" '{language: "en-US", title: "Rabbit Ears", fullDescription: "Full", shortDescription: "Short",
    recentChanges: $notes, featureBullets: ["a", "b"], keywords: ["k"]}')"
images() {
    local type="$1"
    shift
    echo "GET $edits/e1/listings/en-US/$type"
    echo "DELETE $edits/e1/listings/en-US/$type If-Match: \"img-etag-$type\""
    for f in "$@"; do
        echo "GET $edits/e1/listings/en-US/$type"
        echo "POST $edits/e1/listings/en-US/$type/upload If-Match: \"img-etag-$type\" @$f"
    done
}
release="$token
GET $edits
POST $edits
GET $edits/e1/apks
GET $edits/e1/apks/A1
PUT $edits/e1/apks/A1/replace If-Match: \"apk-etag\" fileName: rabbit-ears-android-v1.20.7.apk @$apk
GET $edits/e1/listings/en-US
PUT $edits/e1/listings/en-US If-Match: \"listing-etag\" $listing
$(images screenshots screenshots/tablet/01-home.png screenshots/tablet/02-movie.png)
$(images firetv-screenshots screenshots/tv/01-home.png screenshots/tv/02-movie.png)
POST $edits/e1/validate
GET $edits/e1"
out="$(submit)" || fail "release: $out"
[[ "$out" == *"versionCode 7 submitted to Amazon Appstore review" ]] || fail "release said: $out"
expect "$release
POST $edits/e1/commit If-Match: \"edit-etag\"" "release"
! grep -q -e STAGING_V1 -e VPKG "$tmp/log" || fail "the Vega package was touched"
! grep -q '^DELETE .*e1 ' "$tmp/log" || fail "a committed edit was deleted"
[ "$(cat "$tmp/token-request")" = "grant_type=client_credentials client_id=fake-client-id client_secret=fake-secret scope=appstore::apps:readwrite " ] ||
    fail "token request: $(cat "$tmp/token-request")"

# What's New takes whole days up to 4000 characters, not Play's 500.
out="$(submit GITHUB_REF_NAME=v1.20.9 FAKE_APKS='[{"versionCode":5,"id":"A1","name":"APK1"}]')" || fail "limit: $out"
[[ "$(grep '^PUT .*en-US ' "$tmp/log")" == *"\"recentChanges\":\"· $(long 2500 b)\","* ]] || fail "limit: requests were:
$(cat "$tmp/log")"
out="$(submit GITHUB_REF_NAME=v1.20.11)" && fail "an oversized day passed"
[[ "$out" == *"the newest day in changelog-android.json, 2026-05-01, is 4001 characters; Amazon allows 4000"* ]] || fail "oversized: $out"
grep -q "^DELETE $edits/e1 " "$tmp/log" || fail "an oversized day left the edit"
! grep -q -e '^PUT' "$tmp/log" || fail "an oversized day wrote"

# A failure anywhere after the edit exists deletes it, committing nothing.
for step in /replace /listings/en-US/screenshots/upload /listings/en-US/firetv-screenshots /validate; do
    out="$(submit FAKE_FAIL="$step")" && fail "a failed $step passed"
    [[ "$out" == *"answered HTTP 500"* ]] || fail "failed $step: $out"
    grep -q "^DELETE $edits/e1 If-Match: \"edit-etag\"" "$tmp/log" || fail "failed $step left the edit"
    ! grep -q commit "$tmp/log" || fail "failed $step committed"
done
out="$(submit FAKE_VALIDATE=1)" && fail "a validation failure passed"
[[ "$out" == *"answered HTTP 403"*"title too long"* ]] || fail "validation said: $out"
[ "$(tail -1 "$tmp/log")" = "DELETE $edits/e1 If-Match: \"edit-etag\"" ] || fail "validation left the edit: $(tail -2 "$tmp/log")"
! grep -q commit "$tmp/log" || fail "a validation failure committed"

# Changes already in review refuse the commit with 412: the edit is deleted and the run succeeds.
out="$(submit FAKE_COMMIT=412)" || fail "commit 412: $out"
[[ "$out" == *"::warning::Amazon has changes in review"*"so Fire OS v1.20.7 was not submitted"* ]] || fail "412 said: $out"
[[ "$out" != *"versionCode 7 submitted"* ]] || fail "412 claimed a submission: $out"
expect "$release
POST $edits/e1/commit If-Match: \"edit-etag\"
GET $edits/e1
DELETE $edits/e1 If-Match: \"edit-etag\"" "commit 412"
out="$(submit FAKE_COMMIT=403)" && fail "a refused commit passed"
grep -q "^DELETE $edits/e1 " "$tmp/log" || fail "a refused commit left the edit"

# status reads only.
out="$(amazon status "${secrets[@]}" 'FAKE_ACTIVE={"id":"eA","status":"REVIEW"}' FAKE_APKS='[{"versionCode":430,"id":"M2","name":"APK1"},{"versionCode":90,"id":"STAGING_V1","name":"VPKG1"}]')" ||
    fail "status: $out"
[ "$out" = "active edit eA status REVIEW
active fireos versionCode 430
active vega versionCode 90
live edit live1 status LIVE
live versions: first version; not readable through the API" ] || fail "status said: $out"
no_writes status
expect "$token
GET $edits
GET $edits/eA/apks
GET $edits/previous
GET $edits/live1/apks" status
out="$(amazon status "${secrets[@]}" FAKE_ACTIVE_CODE=404 FAKE_LIVE_APKS_CODE=200 \
    FAKE_LIVE_APKS='[{"versionCode":430,"id":"M2","name":"APK1"}]')" || fail "status without an edit: $out"
[ "$out" = "no open edit
live edit live1 status LIVE
live fireos versionCode 430" ] || fail "status without an edit said: $out"
no_writes "status without an edit"

echo "amazon-release.sh: all checks passed"
