#!/usr/bin/env bash
# Builds with the upload key and releases to Google Play. CI only.
#
#   release.sh upload   a push to main: builds the signed App Bundle and sends
#                       it to the Internal testing track.
#   release.sh promote  a v* tag: builds the signed APK and App Bundle, puts the
#                       APK's versionCode on the Closed testing track with
#                       What's New, and sends the bundle first only if Play does
#                       not hold that versionCode. Play takes each versionCode
#                       once.
#
# Production is promoted by hand in Play Console.
#
# The APK is built, verified and staged at build/rabbit-ears-android-<tag>.apk
# before Play is called, so the GitHub Release has it whatever Play answers.
# When Play has changes in review it refuses the commit with the reason
# CHANGES_ALREADY_IN_REVIEW; the script then discards its edit, warns that the
# track was not updated, and succeeds. Every other Play failure fails it.
#
#   ANDROID_UPLOAD_KEYSTORE           the upload keystore, PKCS12, base64; key alias "upload"
#   ANDROID_UPLOAD_KEYSTORE_PASSWORD  its password, which is also the key's
#   GOOGLE_PLAY_SERVICE_ACCOUNT_KEY   the service account's JSON key, base64
#   RUNNER_TEMP                       a directory the job's runner empties at its end
#   GITHUB_REF_NAME                   promote only: the release's tag, which names the APK
#   ANDROID_BUILD_TOOLS               directory containing apksigner and aapt
set -euo pipefail
cd "$(dirname "$0")/.."

die() { echo "error: $*" >&2; exit 1; }

mode="${1:-}"
case "$mode" in
    # "internal" and "alpha" are the Play Developer API's names for Internal
    # and Closed testing.
    upload) track=internal track_name="Internal testing" ;;
    promote) track=alpha track_name="Closed testing" ;;
    *) die "usage: release.sh upload|promote" ;;
esac

[ -n "${CI:-}" ] || die "releases are produced by CI only; cut one with: make deploy"
missing=""
for var in ANDROID_UPLOAD_KEYSTORE ANDROID_UPLOAD_KEYSTORE_PASSWORD GOOGLE_PLAY_SERVICE_ACCOUNT_KEY; do
    [ -n "${!var:-}" ] || missing="$missing $var"
done
[ -z "$missing" ] || die "repository secrets not set:$missing"
[ -n "${RUNNER_TEMP:-}" ] || die "RUNNER_TEMP is not set; this runs only in a GitHub Actions job"
[ "$mode" = upload ] || [ -n "${GITHUB_REF_NAME:-}" ] ||
    die "GITHUB_REF_NAME is not set; this runs only in a GitHub Actions job"
[ -n "${ANDROID_BUILD_TOOLS:-}" ] || die "ANDROID_BUILD_TOOLS is not set; run through make release"

# Play knows the app by its applicationId, fixed for good by the first
# upload.
package=enterprises.legitimate.rabbitears
bundle=app/build/outputs/bundle/release/app-release.aab
edits="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$package/edits"
uploads="https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$package/edits"

apk=app/build/outputs/apk/release/app-release.apk
release_apk="build/rabbit-ears-android-${GITHUB_REF_NAME:-}.apk"
[ "$mode" = upload ] || rm -f "$release_apk"
keystore="$RUNNER_TEMP/upload.keystore"
trap 'rm -f "$keystore"' EXIT
(umask 077 && printf '%s' "$ANDROID_UPLOAD_KEYSTORE" | base64 --decode > "$keystore") ||
    die "ANDROID_UPLOAD_KEYSTORE is not base64"
# No daemon or configuration cache entry outlives the build that read the password.
tasks=(:app:bundleRelease)
[ "$mode" = promote ] && tasks+=(:app:assembleRelease)
ANDROID_UPLOAD_KEYSTORE_FILE="$keystore" \
    ./gradlew --quiet --no-daemon --no-configuration-cache "${tasks[@]}"
rm -f "$keystore"

code=""
if [ "$mode" = promote ]; then
    "$ANDROID_BUILD_TOOLS/apksigner" verify "$apk"
    badging="$("$ANDROID_BUILD_TOOLS/aapt" dump badging "$apk")"
    [[ "$badging" != *application-debuggable* ]] || die "release APK has debugging enabled"
    code="$(sed -n "s/^package:.* versionCode='\([0-9]*\)'.*/\1/p" <<< "$badging")"
    [ -n "$code" ] || die "the release APK names no versionCode"
    mkdir -p build
    mv "$apk" "$release_apk"
fi

# shellcheck source-path=SCRIPTDIR source=play-api.sh
source "$(dirname "$0")/play-api.sh"
# shellcheck source-path=SCRIPTDIR source=store-listing.sh
source "$(dirname "$0")/store-listing.sh"

# whats_new <the Closed testing track's JSON>: the changelog days at the tag
# newer than the newest day at the tag of the versionCode the track holds,
# plus that day's notes the held tag lacks (a second release on one day),
# newest first, as whole days up to Play's limit. A tag is
# v<M.m>.<versionCode>; a versionCode promoted by hand in Play Console has no
# tag, and is read at the commit it counts, its `git rev-list --count`.
whats_new() {
    local live tag="" old='[]' result
    live="$(jq -r '[.releases[]? | select(.status == "completed") | .versionCodes[] | tonumber] | max // empty' <<< "$1")"
    if [ -n "$live" ]; then
        tag="$(git tag --list "v*.*.$live")"
        if [ -z "$tag" ]; then
            tag="$(git rev-list --reverse "$GITHUB_REF_NAME" | sed -n "${live}p")"
            [ -n "$tag" ] && [ "$(git rev-list --count "$tag")" = "$live" ] ||
                die "Closed testing holds versionCode $live, which neither a v*.*.$live tag nor commit $live of $GITHUB_REF_NAME names"
        fi
        [ "$(wc -l <<< "$tag")" -eq 1 ] ||
            die "Closed testing holds versionCode $live, which more than one v*.*.$live tag names"
        # A tag from before the file existed has no entries.
        old="$(git show "$tag:changelog-android.json" 2>/dev/null || echo '[]')"
    fi
    result="$(git show "$GITHUB_REF_NAME:changelog-android.json" | jq -c --argjson old "$old" --argjson limit 500 '
        ([$old[].date] | max) as $cutoff
        | [$old[] | select(.date == $cutoff) | .changes[]] as $seen
        | [.[] | select($cutoff == null or .date >= $cutoff)
            | if .date == $cutoff then .changes -= $seen else . end
            | select(.changes | length > 0)] as $newer
        | reduce ($newer[] | [.changes[] | "· " + .] | join("\n")) as $day ({first: $newer[0].date};
            if .over then . else
                ((if .text then .text + "\n" else "" end) + $day) as $grown
                # A day is whole or absent: an overflowing day ends the text, even if an older day would fit.
                | if ($grown | length) > $limit then .over = ($grown | length) else .text = $grown end
            end)
        | .cutoff = $cutoff')" || die "$GITHUB_REF_NAME has no readable changelog-android.json"
    if jq -e '.text' <<< "$result" >/dev/null; then
        jq -r .text <<< "$result"
    elif jq -e '.first' <<< "$result" >/dev/null; then
        die "the newest day in changelog-android.json, $(jq -r .first <<< "$result"), is $(jq -r .over <<< "$result") characters; Play allows 500"
    else
        die "changelog-android.json has no entry${tag:+ newer than $(jq -r .cutoff <<< "$result"), the newest at $tag, nor a new note on that day}; add an entry"
    fi
}

edit="$(call -H @<(auth) --json '{}' "$edits" | jq -er .id)"
notes=""
if [ "$mode" = promote ]; then
    closed="$(call -H @<(auth) "$edits/$edit/tracks/$track")"
    notes="$(whats_new "$closed")"
fi
# A tag whose main upload never happened sends the bundle once; otherwise the
# versionCode Play already holds is promoted without a second upload.
if [ -z "$code" ] || ! call -H @<(auth) "$edits/$edit/bundles" |
    jq -e --arg code "$code" '[.bundles[]?.versionCode | tostring] | index($code)' >/dev/null; then
    code="$(call -H @<(auth) -H 'Content-Type: application/octet-stream' --data-binary @"$bundle" \
        "$uploads/$edit/bundles?uploadType=media" | jq -er .versionCode)"
fi
call -H @<(auth) -X PUT \
    --json "$(jq -nc --arg code "$code" --arg notes "$notes" '{releases: [{versionCodes: [$code], status: "completed"}
        + if $notes == "" then {} else {releaseNotes: [{language: "en-US", text: $notes}]} end]}')" \
    "$edits/$edit/tracks/$track" >/dev/null
# The listing's screenshots ride in the same edit, so Play reviews them with
# the release instead of holding it behind a review of their own.
[ "$mode" = upload ] || listing_into "$edit"
# A release already in review, such as a production promotion made in Play
# Console, stays in review: the commit fails instead of cancelling it. That
# refusal alone is tolerated; the next release sends this versionCode on.
if ! call -H @<(auth) --data '' "$edits/$edit:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW" >/dev/null; then
    jq -e '[.error.details[]?.reason] | index("CHANGES_ALREADY_IN_REVIEW")' <<< "$call_error" >/dev/null || exit 1
    call -H @<(auth) -X DELETE "$edits/$edit" >/dev/null || true
    echo "::warning::$track_name was not updated because Play has changes in review; $([ "$mode" = promote ] && echo "the next tag promotes" || echo "the next push to main uploads")."
    exit 0
fi
echo "versionCode $code is on Google Play's $track_name track"
