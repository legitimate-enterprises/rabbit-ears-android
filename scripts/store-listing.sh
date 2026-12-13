#!/usr/bin/env bash
# Replaces the Google Play listing's en-US phone and 10-inch tablet screenshots
# with screenshots/phone/ and screenshots/tablet/, in file order, for each set
# whose SHA-256 hashes differ from the images Play holds.
#
#   GOOGLE_PLAY_SERVICE_ACCOUNT_KEY   the service account's JSON key, base64
#   DRY_RUN=1                         say what would change; change nothing
set -euo pipefail
cd "$(dirname "$0")/.."

die() { echo "error: $*" >&2; exit 1; }

[ -n "${GOOGLE_PLAY_SERVICE_ACCOUNT_KEY:-}" ] || die "repository secrets not set: GOOGLE_PLAY_SERVICE_ACCOUNT_KEY"

package=enterprises.legitimate.rabbitears
edits="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$package/edits"
uploads="https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$package/edits"

source "$(dirname "$0")/play-api.sh"

edit="$(call -H @<(auth) --json '{}' "$edits" | jq -er .id)"
changed=""
for set in phone:phoneScreenshots tablet:tenInchScreenshots; do
    dir="screenshots/${set%%:*}" type="${set##*:}"
    files=("$dir"/*.png)
    [ -e "${files[0]}" ] || die "$dir holds no PNG"
    want="$(for f in "${files[@]}"; do openssl dgst -sha256 -r "$f" | cut -d' ' -f1; done)"
    url="$edits/$edit/listings/en-US/$type"
    have="$(call -H @<(auth) "$url" | jq -r '.images[]?.sha256')"
    if [ "$want" = "$have" ]; then
        echo "$type: unchanged, ${#files[@]} images"
        continue
    fi
    changed=1
    echo "$type: $(grep -c . <<< "$have" || true) live images become ${#files[@]} from $dir/"
    [ -z "${DRY_RUN:-}" ] || continue
    call -H @<(auth) -X DELETE "$url" >/dev/null
    for f in "${files[@]}"; do
        sum="$(openssl dgst -sha256 -r "$f" | cut -d' ' -f1)"
        [ "$(call -H @<(auth) -H 'Content-Type: image/png' --data-binary @"$f" \
            "$uploads/$edit/listings/en-US/$type?uploadType=media" | jq -r .image.sha256)" = "$sum" ] ||
            die "Play stored $f under another hash"
    done
done

if [ -n "$changed" ] && [ -z "${DRY_RUN:-}" ]; then
    call -H @<(auth) --data '' "$edits/$edit:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW" >/dev/null
    echo "listing screenshots replaced"
else
    call -H @<(auth) -X DELETE "$edits/$edit" >/dev/null
    echo "listing screenshots not changed"
fi
