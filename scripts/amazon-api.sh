# shellcheck shell=bash
# Sourced by amazon-release.sh. Sets $token from AMAZON_APPSTORE_CLIENT_ID and
# AMAZON_APPSTORE_CLIENT_SECRET and defines call and auth for the Amazon
# Appstore App Submission API; the sourcing script defines die.

# call <curl args>... <url>: leaves the response in $call_body, its HTTP code
# in $call_code and its ETag in $call_etag, and fails on any other than a 2xx
# code, printing Amazon's error on stderr unless $call_tolerate lists the code.
# Called directly, never in a command substitution, which would lose the
# variables. Credentials go to curl on file descriptors, never in its
# arguments, which any process on the runner can list. Needs curl 7.84 or
# later for %header.
call_body="" call_code="" call_etag="" call_tolerate=""
# shellcheck disable=SC2034 # $call_body and $call_etag are the caller's
call() {
    local out rest
    out="$(curl --silent --show-error --connect-timeout 30 --max-time 1800 \
        --write-out $'\n%header{etag}\n%{http_code}' "$@")" || true
    call_code="${out##*$'\n'}"
    rest="${out%$'\n'*}"
    call_etag="${rest##*$'\n'}"
    call_body="${rest%$'\n'*}"
    [[ "$call_code" != 2?? ]] || return 0
    [[ " $call_tolerate " == *" $call_code "* ]] ||
        echo "error: ${*: -1} answered HTTP $call_code: $call_body" >&2
    return 1
}
auth() { printf 'Authorization: Bearer %s\n' "$token"; }

call --data-urlencode grant_type=client_credentials \
    --data-urlencode client_id@<(printf '%s' "$AMAZON_APPSTORE_CLIENT_ID") \
    --data-urlencode client_secret@<(printf '%s' "$AMAZON_APPSTORE_CLIENT_SECRET") \
    --data-urlencode scope=appstore::apps:readwrite \
    https://api.amazon.com/auth/o2/token
token="$(jq -er .access_token <<< "$call_body")" || die "Amazon issued no access token"
