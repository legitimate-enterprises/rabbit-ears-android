# shellcheck shell=bash
# Sourced by release.sh and amazon-release.sh; the sourcing script defines die
# and sets GITHUB_REF_NAME.

# whats_new <versionCode the store holds, or empty> <character limit>
# <what holds it> <store>: the changelog days at the tag newer than the newest
# day at the tag of the held versionCode, plus that day's notes the held tag
# lacks (a second release on one day), newest first, as whole days up to the
# limit. A tag is v<M.m>.<versionCode>; a versionCode released by hand in a
# store console has no tag, and is read at the commit it counts, its
# `git rev-list --count`.
whats_new() {
    local live="$1" limit="$2" holder="$3" store="$4" tag="" old='[]' result
    if [ -n "$live" ]; then
        tag="$(git tag --list "v*.*.$live")"
        if [ -z "$tag" ]; then
            tag="$(git rev-list --reverse "$GITHUB_REF_NAME" | sed -n "${live}p")"
            [ -n "$tag" ] && [ "$(git rev-list --count "$tag")" = "$live" ] ||
                die "$holder holds versionCode $live, which neither a v*.*.$live tag nor commit $live of $GITHUB_REF_NAME names"
        fi
        [ "$(wc -l <<< "$tag")" -eq 1 ] ||
            die "$holder holds versionCode $live, which more than one v*.*.$live tag names"
        # A tag from before the file existed has no entries.
        old="$(git show "$tag:changelog-android.json" 2>/dev/null || echo '[]')"
    fi
    result="$(git show "$GITHUB_REF_NAME:changelog-android.json" | jq -c --argjson old "$old" --argjson limit "$limit" '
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
        die "the newest day in changelog-android.json, $(jq -r .first <<< "$result"), is $(jq -r .over <<< "$result") characters; $store allows $limit"
    else
        die "changelog-android.json has no entry${tag:+ newer than $(jq -r .cutoff <<< "$result"), the newest at $tag, nor a new note on that day}; add an entry"
    fi
}
