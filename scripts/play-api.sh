# shellcheck shell=bash
# Sourced by release.sh and store-listing.sh. Sets $token from
# GOOGLE_PLAY_SERVICE_ACCOUNT_KEY and defines call and auth for the Play
# Developer API; the sourcing script defines die.

b64url() { openssl base64 -A | tr '/+' '_-' | tr -d '='; }

# call <curl args>... <url>: the response body, or Google's error on stderr
# and a failure, leaving that body in $call_error. Credentials go to curl on
# file descriptors, never in its arguments, which any process on the runner
# can list.
call_error=""
call() {
    local out
    out="$(curl --silent --show-error --connect-timeout 30 --max-time 1800 --write-out '\n%{http_code}' "$@")"
    if [[ "${out##*$'\n'}" != 2?? ]]; then
        call_error="${out%$'\n'*}"
        echo "error: ${*: -1} answered HTTP ${out##*$'\n'}: $call_error" >&2
        return 1
    fi
    printf '%s\n' "${out%$'\n'*}"
}
auth() { printf 'Authorization: Bearer %s\n' "$token"; }

account="$(printf '%s' "$GOOGLE_PLAY_SERVICE_ACCOUNT_KEY" | base64 --decode 2>/dev/null)" || true
email="$(printf '%s' "$account" | jq -er .client_email 2>/dev/null)" ||
    die "GOOGLE_PLAY_SERVICE_ACCOUNT_KEY is not a base64 service account JSON key"
now="$(date +%s)"
claims="$(jq -nc --arg iss "$email" --argjson iat "$now" '{iss: $iss,
    scope: "https://www.googleapis.com/auth/androidpublisher",
    aud: "https://oauth2.googleapis.com/token", iat: $iat, exp: ($iat + 3600)}')"
assertion="$(printf '{"alg":"RS256","typ":"JWT"}' | b64url).$(printf '%s' "$claims" | b64url)"
signature="$(printf '%s' "$assertion" |
    openssl dgst -sha256 -sign <(printf '%s' "$account" | jq -r .private_key) | b64url)"
token="$(call --data-urlencode grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer \
    --data-urlencode assertion@<(printf '%s' "$assertion.$signature") \
    https://oauth2.googleapis.com/token | jq -er .access_token)"

