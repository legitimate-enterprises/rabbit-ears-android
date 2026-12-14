#!/usr/bin/env bash
# Tests store-listing.sh in a scratch copy against a fake curl that holds a
# listing of images by hash.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir -p "$tmp/stack/scripts" "$tmp/stack/screenshots/phone" "$tmp/stack/screenshots/tablet" \
    "$tmp/stack/screenshots/tv" "$tmp/stack/assets/google-play" "$tmp/bin"
cp "$here/store-listing.sh" "$here/play-api.sh" "$tmp/stack/scripts/"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$tmp/key.pem" 2>/dev/null
for n in 1 2; do echo "phone $n" > "$tmp/stack/screenshots/phone/0$n-x.png"; done
echo "tablet 1" > "$tmp/stack/screenshots/tablet/01-x.png"
echo "tv 1" > "$tmp/stack/screenshots/tv/01-x.png"
echo "banner" > "$tmp/stack/assets/google-play/tv-banner.png"
echo "feature graphic" > "$tmp/stack/assets/google-play/feature-graphic.png"
sha() { openssl dgst -sha256 -r "$1" | cut -d' ' -f1; }
images() { jq -nc '{images: [$ARGS.positional[] | {sha256: .}]}' --args "$@"; }

# Answers as Google would, logging each call as "<method> <path after /edits>".
cat > "$tmp/bin/curl" <<'EOF2'
#!/usr/bin/env bash
method=GET url="" file=""
while [ $# -gt 0 ]; do
    case "$1" in
        -X) method="$2"; shift ;;
        -H) shift ;;
        --json | --data) method=POST; shift ;;
        --data-binary) method=POST; file="${2#@}"; shift ;;
        --data-urlencode) method=POST; shift ;;
        --write-out | --connect-timeout | --max-time) shift ;;
        -*) ;;
        *) url="$1" ;;
    esac
    shift
done
echo "$method ${url#*/edits}" >> "$FAKE_DIR/log"
case "$url" in
    */token) answer='{"access_token":"t"}' ;;
    */edits) answer='{"id":"e1"}' ;;
    */phoneScreenshots) [ "$method" = GET ] && answer="$(cat "$FAKE_DIR/phone")" || answer='{}' ;;
    */tenInchScreenshots) [ "$method" = GET ] && answer="$(cat "$FAKE_DIR/tablet")" || answer='{}' ;;
    */tvScreenshots) [ "$method" = GET ] && answer="$(cat "$FAKE_DIR/tv")" || answer='{}' ;;
    */tvBanner) [ "$method" = GET ] && answer="$(cat "$FAKE_DIR/banner")" || answer='{}' ;;
    *uploadType=media*) answer="{\"image\":{\"sha256\":\"$(openssl dgst -sha256 -r "$file" | cut -d' ' -f1)\"}}" ;;
    *) answer='{}' ;;
esac
printf '%s\n200' "$answer"
EOF2
chmod +x "$tmp/bin/curl" "$tmp/stack/scripts/store-listing.sh"

account="$(jq -nc --rawfile key "$tmp/key.pem" '{client_email: "ci@example.iam.gserviceaccount.com", private_key: $key}')"
run() {
    rm -f "$tmp/log"
    env PATH="$tmp/bin:$PATH" FAKE_DIR="$tmp" GOOGLE_PLAY_SERVICE_ACCOUNT_KEY="$(printf '%s' "$account" | base64)" \
        "$@" "$tmp/stack/scripts/store-listing.sh" 2>&1
}
phone=("$(sha "$tmp/stack/screenshots/phone/01-x.png")" "$(sha "$tmp/stack/screenshots/phone/02-x.png")")
tablet="$(sha "$tmp/stack/screenshots/tablet/01-x.png")"
tv="$(sha "$tmp/stack/screenshots/tv/01-x.png")"
banner="$(sha "$tmp/stack/assets/google-play/tv-banner.png")"
e=/e1/listings/en-US

# Every set matches, in order: nothing is replaced and the edit is discarded.
images "${phone[@]}" > "$tmp/phone"; images "$tablet" > "$tmp/tablet"; images "$tv" > "$tmp/tv"; images "$banner" > "$tmp/banner"
out="$(run)" || fail "unchanged: $out"
[[ "$out" == *"phoneScreenshots: unchanged"* && "$out" == *"tenInchScreenshots: unchanged"* &&
    "$out" == *"tvScreenshots: unchanged"* && "$out" == *"tvBanner: unchanged"* ]] || fail "unchanged said: $out"
[ "$(sed -n '3,$p' "$tmp/log")" = "GET $e/phoneScreenshots
GET $e/tenInchScreenshots
GET $e/tvScreenshots
GET $e/tvBanner
DELETE /e1" ] || fail "unchanged requests: $(cat "$tmp/log")"

# The same images in another order differ.
images "${phone[1]}" "${phone[0]}" > "$tmp/phone"
out="$(run)" || fail "reordered: $out"
[ "$(grep -c 'phoneScreenshots?uploadType=media' "$tmp/log")" = 2 ] || fail "reordered: $(cat "$tmp/log")"

# Only the changed set is deleted, uploaded in file order, and committed.
images "${phone[@]}" > "$tmp/phone"; images deadbeef > "$tmp/tablet"
out="$(run)" || fail "changed: $out"
[ "$(sed -n '3,$p' "$tmp/log" | sed 's#^\(POST\) .*/applications/[^/]*/edits#\1#; s#.*/edits/e1#/e1#')" = "GET /e1/listings/en-US/phoneScreenshots
GET /e1/listings/en-US/tenInchScreenshots
DELETE /e1/listings/en-US/tenInchScreenshots
POST /e1/listings/en-US/tenInchScreenshots?uploadType=media
GET /e1/listings/en-US/tvScreenshots
GET /e1/listings/en-US/tvBanner
POST /e1:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW" ] || fail "changed requests: $(cat "$tmp/log")"
[[ "$out" == *"tenInchScreenshots: 1 live images become 1"* ]] || fail "changed said: $out"

# A changed banner alone is replaced by the one image.
images "$tablet" > "$tmp/tablet"; images deadbeef > "$tmp/banner"
out="$(run)" || fail "banner: $out"
[[ "$out" == *"tvBanner: 1 live images become 1"* ]] || fail "banner said: $out"
grep -q "^POST $e/tvBanner?uploadType=media" "$tmp/log" || fail "banner not uploaded: $(cat "$tmp/log")"
! grep -q "^DELETE .*tvScreenshots" "$tmp/log" || fail "banner run replaced the TV screenshots"

# A listing with nothing yet gets every set, phone images in file order.
echo '{}' > "$tmp/phone"; echo '{}' > "$tmp/tablet"; echo '{}' > "$tmp/tv"; echo '{}' > "$tmp/banner"
out="$(run)" || fail "empty: $out"
[ "$(grep -c 'uploadType=media' "$tmp/log")" = 5 ] || fail "empty uploads: $(cat "$tmp/log")"

# A dry run reads, changes nothing, and discards its edit.
out="$(run DRY_RUN=1)" || fail "dry run: $out"
! grep -q -e '^DELETE .*Screenshots' -e uploadType -e ':commit' "$tmp/log" || fail "dry run changed the listing: $(cat "$tmp/log")"
grep -q '^DELETE /e1$' "$tmp/log" || fail "dry run kept its edit"
[[ "$out" == *"0 live images become 2"* ]] || fail "dry run said: $out"

# The TV banner is required.
rm "$tmp/stack/assets/google-play/tv-banner.png"
out="$(run)" && fail "ran without the TV banner"
[[ "$out" == *"no PNG matches assets/google-play/tv-banner.png"* ]] || fail "without banner: $out"
echo "banner" > "$tmp/stack/assets/google-play/tv-banner.png"

out="$(run GOOGLE_PLAY_SERVICE_ACCOUNT_KEY=)" && fail "ran without the key"
[[ "$out" == *"GOOGLE_PLAY_SERVICE_ACCOUNT_KEY"* ]] || fail "without key: $out"

echo "store-listing.sh: all checks passed"
