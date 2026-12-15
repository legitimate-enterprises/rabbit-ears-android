#!/usr/bin/env bash
# Replaces the Google Play listing's en-US phone, 10-inch tablet and TV
# screenshots with screenshots/phone/, screenshots/tablet/ and screenshots/tv/,
# in file order, and its TV banner with assets/google-play/tv-banner.png, for
# each image type whose SHA-256 hashes differ from the images Play holds. The
# image types are the Play Developer API's AppImageType values.
#
#   GOOGLE_PLAY_SERVICE_ACCOUNT_KEY   the service account's JSON key, base64
#   DRY_RUN=1                         say what would change; change nothing
#
# release.sh sources it for listing_into, which stages the same replacements in
# the release's own edit, so Play reviews the images and the release together.

# listing_into <edit>: stages the replacements in that edit and sets
# listing_changed when any set differs; the caller commits the edit. Uses the
# caller's call, auth, die, $edits and $uploads.
listing_into() {
    listing_changed=""
    for set in phoneScreenshots:screenshots/phone/*.png tenInchScreenshots:screenshots/tablet/*.png \
        tvScreenshots:screenshots/tv/*.png tvBanner:assets/google-play/tv-banner.png; do
        type="${set%%:*}" glob="${set#*:}"
        # The glob in $glob is meant to expand here.
        # shellcheck disable=SC2206
        files=($glob)
        [ -e "${files[0]}" ] || die "no PNG matches $glob"
        want="$(for f in "${files[@]}"; do openssl dgst -sha256 -r "$f" | cut -d' ' -f1; done)"
        url="$edits/$1/listings/en-US/$type"
        have="$(call -H @<(auth) "$url" | jq -r '.images[]?.sha256')"
        if [ "$want" = "$have" ]; then
            echo "$type: unchanged, ${#files[@]} images"
            continue
        fi
        listing_changed=1
        echo "$type: $(grep -c . <<< "$have" || true) live images become ${#files[@]} from $glob"
        [ -z "${DRY_RUN:-}" ] || continue
        call -H @<(auth) -X DELETE "$url" >/dev/null
        for f in "${files[@]}"; do
            sum="$(openssl dgst -sha256 -r "$f" | cut -d' ' -f1)"
            [ "$(call -H @<(auth) -H 'Content-Type: image/png' --data-binary @"$f" \
                "$uploads/$1/listings/en-US/$type?uploadType=media" | jq -r .image.sha256)" = "$sum" ] ||
                die "Play stored $f under another hash"
        done
    done
}

[ "${BASH_SOURCE[0]}" = "$0" ] || return 0
set -euo pipefail
cd "$(dirname "$0")/.."

die() { echo "error: $*" >&2; exit 1; }

[ -n "${GOOGLE_PLAY_SERVICE_ACCOUNT_KEY:-}" ] || die "repository secrets not set: GOOGLE_PLAY_SERVICE_ACCOUNT_KEY"

package=enterprises.legitimate.rabbitears
edits="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$package/edits"
uploads="https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$package/edits"

# shellcheck source-path=SCRIPTDIR source=play-api.sh
source "$(dirname "$0")/play-api.sh"

edit="$(call -H @<(auth) --json '{}' "$edits" | jq -er .id)"
listing_into "$edit"
if [ -n "$listing_changed" ] && [ -z "${DRY_RUN:-}" ]; then
    call -H @<(auth) --data '' "$edits/$edit:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW" >/dev/null
    echo "listing images replaced"
else
    call -H @<(auth) -X DELETE "$edits/$edit" >/dev/null
    echo "listing images not changed"
fi
