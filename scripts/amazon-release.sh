#!/usr/bin/env bash
# Submits the release APK to the Amazon Appstore (Fire OS) for review.
#
#   amazon-release.sh submit <apk>  CI only, a v* tag: replaces the Fire OS
#                                   APK, its What's New and its tablet and
#                                   Fire TV screenshots in a new edit, then
#                                   commits it for review. <apk> is absolute
#                                   or relative to the repository root.
#   amazon-release.sh status        Reads the open edit and the live edit;
#                                   changes nothing.
#
# Fire OS and Vega OS share one Amazon app, edit and listing, and the API
# takes APKs only, so a Vega package (named VPKG*) is never touched. An edit
# this run did not create, such as a Vega submission begun by hand or one in
# review, is never modified or deleted: the run warns and succeeds. An edit
# this run created is deleted when the run fails or skips, so it never leaves
# a draft that blocks the next one.
#
#   AMAZON_APPSTORE_CLIENT_ID      the security profile's client id
#   AMAZON_APPSTORE_CLIENT_SECRET  its client secret
#   GITHUB_REF_NAME                submit only: the release's tag, v<M.m>.<versionCode>
set -euo pipefail
cd "$(dirname "$0")/.."

die() { echo "error: $*" >&2; exit 1; }

mode="${1:-}"
case "$mode" in
    submit) apk="${2:-}"; [ -n "$apk" ] || die "usage: amazon-release.sh submit <apk>" ;;
    status) ;;
    *) die "usage: amazon-release.sh submit <apk> | status" ;;
esac

missing=""
for var in AMAZON_APPSTORE_CLIENT_ID AMAZON_APPSTORE_CLIENT_SECRET; do
    [ -n "${!var:-}" ] || missing="$missing $var"
done
if [ "$mode" = submit ]; then
    [ -n "${CI:-}" ] || die "submissions are made by CI only; cut a release with: make deploy"
    [[ "${GITHUB_REF_NAME:-}" =~ ^v[0-9]+\.[0-9]+\.([0-9]+)$ ]] ||
        die "GITHUB_REF_NAME is not a v<M.m>.<versionCode> tag; this runs only in a GitHub Actions job for a release tag"
    code="${BASH_REMATCH[1]}"
    [ -f "$apk" ] || die "$apk is not a file"
fi
[ -z "$missing" ] || die "repository secrets not set:$missing"

# Amazon knows the app by its package name, as Play does.
package=enterprises.legitimate.rabbitears
edits="https://developer.amazon.com/api/appstore/v1/applications/$package/edits"
# Amazon documents no length for recentChanges; its Store Listing page gives
# 4,000 characters for the long description, the largest text field.
notes_limit=4000

# shellcheck source-path=SCRIPTDIR source=amazon-api.sh
source "$(dirname "$0")/amazon-api.sh"
# shellcheck source-path=SCRIPTDIR source=whats-new.sh
source "$(dirname "$0")/whats-new.sh"

# apk_lines <apks JSON>: "fireos versionCode N" or "vega versionCode N" for each APK.
apk_lines() {
    jq -r '.[] | "\(if (.name // "") | startswith("VPKG") then "vega" else "fireos" end) versionCode \(.versionCode)"' <<< "$1"
}

if [ "$mode" = status ]; then
    # An empty body or a 404 is no open edit.
    call_tolerate=404 call -H @<(auth) "$edits" || [ "$call_code" = 404 ]
    active="$(jq -r '.id? // empty' <<< "$call_body" 2>/dev/null || true)"
    if [ -n "$active" ]; then
        echo "active edit $active status $(jq -r '.status // "UNKNOWN"' <<< "$call_body")"
        call -H @<(auth) "$edits/$active/apks"
        apk_lines "$call_body" | sed 's/^/active /'
    else
        echo "no open edit"
    fi
    call_tolerate=404 call -H @<(auth) "$edits/previous" || [ "$call_code" = 404 ]
    live="$(jq -r '.id? // empty' <<< "$call_body" 2>/dev/null || true)"
    if [ -z "$live" ]; then
        echo "no live edit"
        exit 0
    fi
    echo "live edit $live status $(jq -r '.status // "UNKNOWN"' <<< "$call_body")"
    # The first version of an app is refused every sub-resource.
    call_tolerate=403 call -H @<(auth) "$edits/$live/apks" || [ "$call_code" = 403 ]
    if [ "$call_code" = 403 ]; then
        echo "live versions: first version; not readable through the API"
    else
        apk_lines "$call_body" | sed 's/^/live /'
    fi
    exit 0
fi

# skip <why>: a skip is no failure; the next release submits.
skip() {
    echo "::warning::$1, so Fire OS $GITHUB_REF_NAME was not submitted to Amazon Appstore"
    exit 0
}

# guarded <resource url> <curl args>... <url>: sends the write with the ETag
# of the resource it changes, read just before.
guarded() {
    local resource="$1"
    shift
    call -H @<(auth) "$resource"
    [ -n "$call_etag" ] || die "$resource answered no ETag"
    call -H @<(auth) -H "If-Match: $call_etag" "$@"
}

call_tolerate=404 call -H @<(auth) "$edits" || [ "$call_code" = 404 ]
active="$(jq -r '.id? // empty' <<< "$call_body" 2>/dev/null || true)"
if [ -n "$active" ]; then
    status="$(jq -r '.status // "UNKNOWN"' <<< "$call_body")"
    if [ "$status" = REVIEW ]; then
        skip "Amazon has an edit in review ($active)"
    fi
    skip "Amazon has an open $status edit ($active), such as a Vega submission started by hand"
fi

call -H @<(auth) --data '' "$edits"
edit="$(jq -er .id <<< "$call_body")"
cleanup() {
    [ -n "$edit" ] || return 0
    local id="$edit"
    edit=""
    if call -H @<(auth) "$edits/$id" && call -H @<(auth) -H "If-Match: $call_etag" -X DELETE "$edits/$id"; then
        echo "deleted edit $id"
    else
        echo "::warning::could not delete edit $id; Amazon accepts no other edit until it is deleted in the Developer Console"
    fi
}
trap cleanup EXIT

call -H @<(auth) "$edits/$edit/apks"
fireos="$(jq -c '[.[] | select((.name // "") | startswith("VPKG") | not)]' <<< "$call_body")"
[ "$(jq length <<< "$fireos")" -eq 1 ] ||
    die "Amazon holds $(jq length <<< "$fireos") Fire OS APKs, not one: $call_body"
apk_id="$(jq -er '.[0].id' <<< "$fireos")"
live="$(jq -er '.[0].versionCode' <<< "$fireos")"
if [ "$live" -ge "$code" ]; then
    skip "Amazon already holds versionCode $live"
fi

notes="$(whats_new "$live" "$notes_limit" Amazon Amazon)"

# Without fileName, the console lists the APK under a random id.
guarded "$edits/$edit/apks/$apk_id" -X PUT -H 'Content-Type: application/octet-stream' \
    -H "fileName: $(basename "$apk")" --data-binary @"$apk" "$edits/$edit/apks/$apk_id/replace"

# The whole listing goes back, as the API has no partial update.
call -H @<(auth) "$edits/$edit/listings/en-US"
listing="$(jq -c --arg notes "$notes" '.recentChanges = $notes' <<< "$call_body")"
call -H @<(auth) -H "If-Match: $call_etag" -X PUT --json "$listing" "$edits/$edit/listings/en-US"

# Images have no hashes to compare, so each set is replaced whole. The Fire TV
# set is shared by Fire OS and Vega OS.
for set in screenshots:screenshots/tablet/*.png firetv-screenshots:screenshots/tv/*.png; do
    type="${set%%:*}" glob="${set#*:}"
    # The glob in $glob is meant to expand here.
    # shellcheck disable=SC2206
    files=($glob)
    [ -e "${files[0]}" ] || die "no PNG matches $glob"
    images="$edits/$edit/listings/en-US/$type"
    guarded "$images" -X DELETE "$images"
    for f in "${files[@]}"; do
        guarded "$images" -H 'Content-Type: application/octet-stream' --data-binary @"$f" "$images/upload"
    done
done

call -H @<(auth) --data '' "$edits/$edit/validate"
call -H @<(auth) "$edits/$edit"
if ! call_tolerate=412 call -H @<(auth) -H "If-Match: $call_etag" --data '' "$edits/$edit/commit"; then
    [ "$call_code" = 412 ] || exit 1
    skip "Amazon has changes in review ($call_body)"
fi
edit=""
echo "versionCode $code submitted to Amazon Appstore review"
