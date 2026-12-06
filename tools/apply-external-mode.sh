#!/system/bin/sh
# shellcheck shell=sh disable=SC2086
# Android shell. Persist one mode on one physical external display, once.
# Usage: sh apply-external-mode.sh UNIQUE_ID WIDTH HEIGHT HZ | UNIQUE_ID fluid
set -u
# The only intentional word splits are the nine numeric fields returned by snapshot.
set -f
export LC_ALL=C
fail() { printf '%s\n' "$*" >&2; exit 1; }

case $# in
    2) [ "$2" = fluid ] || fail "Expected UNIQUE_ID fluid."; width=0; height=0; rate=0 ;;
    4) width=$2; height=$3; rate=$4
       awk -v w="$width" -v h="$height" -v r="$rate" 'BEGIN {
           exit !(w ~ /^[1-9][0-9]*$/ && h ~ /^[1-9][0-9]*$/ &&
                  r ~ /^[0-9]+([.][0-9]+)?$/ && r+0 > 0)
       }' || fail "Expected positive WIDTH HEIGHT HZ." ;;
    *) fail "Usage: $0 UNIQUE_ID WIDTH HEIGHT HZ | UNIQUE_ID fluid" ;;
esac
uid=$1
case "$uid" in ''|*[!a-zA-Z0-9:._-]*) fail "Invalid physical display unique ID." ;; esac

# Do not invoke an older shell command that doesn't document per-display storage.
help=$(timeout 5 cmd display help 2>&1)
printf '%s\n' "$help" | grep -E 'set-user-preferred-display-mode .*DISPLAY_ID.*STORE_MODE' >/dev/null ||
    fail "Per-display persistent mode command unavailable."

# Output display ID, chosen mode ID/width/height/Hz, active mode ID/width/height/Hz.
# All fields come from ONE DisplayInfo. Exit 2 means absent; anything else is a refusal.
snapshot() {
    lines=$(timeout 5 cmd display get-displays -t external) || return 1
    printf '%s\n' "$lines" | awk -v uid="$uid" -v w="$width" -v h="$height" -v r="$rate" '
        /^Displays:$/ { header=1 }
        /^Display id / && index($0, ", uniqueId \"" uid "\",") {
            if (++found != 1 || $0 !~ /^Display id [1-9][0-9]*: DisplayInfo\{/ ||
                !index($0, ", type EXTERNAL,") || $0 !~ /, isValid=true$/) exit 1
            did=$3; sub(/:$/, "", did)
            if (!index($0, ", displayId " did ",") || !match($0, /, mode [1-9][0-9]*,/)) exit 1
            active=substr($0, RSTART+7, RLENGTH-8)
            start=index($0, ", supportedModes [")
            if (!start) exit 1
            modes=substr($0, start+length(", supportedModes ["))
            while (match(modes, /^\{[^{}]*\}/)) {
                entry=substr(modes, 2, RLENGTH-2)
                modes=substr(modes, RLENGTH+1)
                split("", f)
                n=split(entry, pairs, ", ")
                for (i=1; i<=n; ++i) {
                    eq=index(pairs[i], "=")
                    if (eq) f[substr(pairs[i],1,eq-1)]=substr(pairs[i],eq+1)
                }
                id=f["id"]; mw=f["width"]; mh=f["height"]; hz=f["fps"]
                if (id !~ /^[1-9][0-9]*$/ || seen[id]++ ||
                    mw !~ /^[1-9][0-9]*$/ || mh !~ /^[1-9][0-9]*$/ ||
                    hz !~ /^[0-9]+([.][0-9]+)?$/ || hz+0<=0) exit 1
                if (id==active) { aw=mw; ah=mh; ar=hz }
                # Corrected and synthetic entries need not correspond to a physical timing.
                physical=(!("sfModeId" in f) || f["sfModeId"] ~ /^[0-9]+$/) &&
                    (!("parentModeId" in f) || f["parentModeId"] == "-1") &&
                    entry !~ /FLAG_(ANISOTROPY_CORRECTION|SYNTHETIC)|[Ss]ynthetic=true/
                delta=hz-r; if (delta<0) delta=-delta
                # Android float clocks (e.g. 60.000004) may differ around an exact target.
                if (physical && (w==0 || (w==mw && h==mh && delta<0.001))) {
                    if (!best || (w==0 && (hz+0>br+0 || (hz+0==br+0 && mw*mh>bw*bh))) ||
                        (w!=0 && delta<distance)) {
                        best=id; bw=mw; bh=mh; br=hz; distance=delta
                    }
                }
                if (substr(modes,1,2)==", ") modes=substr(modes,3)
                else break
            }
            if (substr(modes,1,1)!="]" || !aw || !best ||
                !index(modes, ", type EXTERNAL, uniqueId \"" uid "\", app ")) exit 1
            valid=1
        }
        END {
            if (!header || found>1 || (found && !valid)) exit 1
            if (!found) exit 2
            print did, best, bw, bh, br, active, aw, ah, ar
        }'
}

printf 'Waiting for external display %s\n' "$uid"
deadline=$(( $(date +%s) + 480 ))
while :; do
    state=$(snapshot) && break
    [ "$?" -eq 2 ] || fail "External display snapshot or requested mode unavailable."
    [ "$(date +%s)" -lt "$deadline" ] || fail "Timed out waiting for external display."
    sleep 2
done
set -- $state
id=$1; mode=$2; width_out=$3; height_out=$4; hz_out=$5
previous=$(timeout 5 cmd display get-user-preferred-display-mode "$id" 2>&1) ||
    fail "Previous preference unavailable: $previous"
case "$previous" in 'User preferred display mode: '*) ;; *) fail "Unexpected previous preference: $previous" ;; esac
printf '%s\n' "$previous"
printf 'Target: %s display=%s mode=%s %sx%s@%s\n' "$uid" "$id" "$mode" "$width_out" "$height_out" "$hz_out"

# Recheck identity and supported timing immediately before the sole write.
state=$(snapshot) || fail "External display changed before applying."
set -- $state
[ "$1 $2 $3 $4 $5" = "$id $mode $width_out $height_out $hz_out" ] ||
    fail "External display or supported mode changed before applying."
printf 'Before: mode=%s %sx%s@%s\n' "$6" "$7" "$8" "$9"
result=$(timeout 8 cmd display set-user-preferred-display-mode "$3" "$4" "$5" "$1" true 2>&1)
rc=$?
printf 'System return: %s %s\n' "$rc" "$result"
[ "$rc" -eq 0 ] || fail "Mode request failed."

deadline=$(( $(date +%s) + 20 ))
while :; do
    state=$(snapshot) || fail "External display or mode disappeared after the request."
    set -- $state
    [ "$1" = "$id" ] || fail "External display reconnected under a different ID."
    actual="mode=$6 ${7}x${8}@$9"
    if [ "$3 $4 $5" = "$width_out $height_out $hz_out" ] &&
       [ "$6" = "$2" ]; then
        printf 'Active: %s\n' "$actual"
        exit 0
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
        printf 'Last actual: %s\n' "$actual"
        fail "Mode did not become active."
    fi
    sleep 1
done
