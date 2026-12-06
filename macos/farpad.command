#!/bin/bash

fail() {
    exec 9>&-  # Release the lock before the Terminal window waits for input.
    printf '\n%s\n' "$1" >&2
    if [[ -t 0 && -t 1 ]]; then
        read -r -p 'Press Return to exit…' _ || true
    fi
    exit 1
}

# Finder may start Terminal without the user's usual package manager or Android SDK paths.
export PATH="${PATH:+$PATH:}/opt/homebrew/bin:/usr/local/bin:/opt/local/bin:${ANDROID_HOME:+$ANDROID_HOME/platform-tools:}${ANDROID_SDK_ROOT:+$ANDROID_SDK_ROOT/platform-tools:}$HOME/Library/Android/sdk/platform-tools:/usr/bin:/bin"
scrcpy=$(command -v scrcpy) || fail 'Install scrcpy first (brew install scrcpy).'
ADB=$(command -v adb) || fail 'Install Android SDK Platform-Tools (brew install --cask android-platform-tools).'
export ADB
scrcpy_help=$("$scrcpy" --help) || fail 'Could not run scrcpy. Check your installation.'
[[ "$scrcpy_help" == *--new-display* && "$scrcpy_help" == *--flex-display* ]] ||
    fail 'This launcher needs a scrcpy build with --new-display and --flex-display. Update scrcpy and try again.'

[[ $# -eq 0 || ( $# -eq 1 && -n "$1" ) ]] || fail 'Usage: farpad.command [ADB_SERIAL]'
requested=${1:-}
reconnect_deadline=0
adb_query() {
    if (( reconnect_deadline )); then
        local remaining=$((reconnect_deadline - SECONDS))
        (( remaining > 0 )) || return 1
        (( remaining <= 2 )) || remaining=2
        # Bound every adb query by the same reconnection deadline.
        /usr/bin/perl -e 'alarm shift; exec @ARGV or exit 1' "$remaining" "$ADB" "$@" 9>&- 2>/dev/null
    else
        "$ADB" "$@" 9>&- 2>/dev/null
    fi
}

wireless() { [[ "$1" == *:* || "$1" == *._adb-tls-connect._tcp* ]]; }

list_candidates() {
    local id state qemu
    candidates=()
    devices=$(adb_query devices) || return 1
    while read -r id state _; do
        [[ -n "$id" && "$state" == device && "$id" != emulator-* ]] || continue
        [[ -z "$requested" || "$id" == "$requested" ]] || continue
        if wireless "$id"; then
            # A TCP-connected emulator can appear under a normal host:port serial.
            if ! qemu=$(adb_query -s "$id" shell 'getprop ro.kernel.qemu; getprop ro.boot.qemu'); then
                # During recovery, ignore unresponsive transports and look for the original phone.
                (( reconnect_deadline )) && continue
                return 1
            fi
            [[ "$qemu" != *1* ]] || continue
            candidates+=("$id")
        else
            candidates=("$id" "${candidates[@]}")
        fi
    done <<< "$devices"
}

device_identity() {
    local id=$1 kind=$2 value
    case "$kind" in
        hardware)
            value=$(adb_query -s "$id" shell getprop ro.serialno) || return 1
            value=${value%$'\r'}
            case "$value" in ''|unknown|null|none|0123456789ABCDEF|0123456789abcdef|*[!a-zA-Z0-9._-]*) return 1 ;; esac
            [[ ! "$value" =~ ^0+$ ]] || return 1 ;;
        android)
            value=$(adb_query -s "$id" shell settings get secure android_id) || return 1
            value=${value%$'\r'}
            [[ "$value" =~ ^[[:xdigit:]]{1,16}$ && ! "$value" =~ ^0+$ ]] || return 1 ;;
        boot)
            value=$(adb_query -s "$id" shell cat /proc/sys/kernel/random/boot_id) || return 1
            value=${value%$'\r'}
            [[ "$value" =~ ^[[:xdigit:]]{8}(-[[:xdigit:]]{4}){3}-[[:xdigit:]]{12}$ ]] || return 1 ;;
    esac
    printf '%s:%s\n' "$kind" "$value"
}

# Verify device identities before treating different adb addresses as one phone.
same_phone() {
    local id=$1 candidate_boot
    [[ -n "$hardware" && -n "$android" ]] || return 1
    [[ "$(device_identity "$id" hardware)" == "$hardware" &&
       "$(device_identity "$id" android)" == "$android" ]] || return 1
    candidate_boot=$(device_identity "$id" boot) || candidate_boot=
    [[ "$candidate_boot" == "$boot" ]]
}

list_candidates || fail 'Could not read connected adb devices. Check the connection and try again.'
if (( ${#candidates[@]} == 0 )); then
    printf '%s\n' "$devices" >&2
    fail 'No authorized phone matched. Check USB or wireless debugging, accept the prompt on your phone, and verify the serial with adb devices.'
fi
serial=${candidates[0]}
hardware=$(device_identity "$serial" hardware) || hardware=
android=$(device_identity "$serial" android) || android=
boot=$(device_identity "$serial" boot) || boot=
identity=${hardware:-${android:-adb:$serial}}
for id in "${candidates[@]:1}"; do
    if ! same_phone "$id"; then
        printf '  %s\n' "${candidates[@]}" >&2
        fail 'More than one possible phone. Run farpad.command with the adb serial of the phone you want.'
    fi
done

# Closing the descriptor releases flock. Keep the file so concurrent launches lock the same inode.
state_dir=$(getconf DARWIN_USER_TEMP_DIR) || fail 'Could not locate the macOS user temporary directory.'
# Use the same identity evidence across transports, including a boot ID when readable.
# Some phones report the same hardware serial, even when both are connected.
digest=$(printf '%s\n%s\n%s' "$identity" "$android" "$boot" | /usr/bin/shasum -a 256) || fail 'Could not identify this casting session.'
exec 9>>"${state_dir%/}/io.github.soulteary.farpad.${digest%% *}.lock" || fail 'Could not open the session lock.'
/usr/bin/perl -MFcntl=:flock -e 'flock(STDIN, LOCK_EX | LOCK_NB) or exit($!{EWOULDBLOCK} ? 75 : 1)' <&9
case $? in
    0) ;;
    75) printf '%s\n' 'This phone already has a FarPad session. Use the existing window.'; exit 0 ;;
    *) fail 'Could not lock the casting session for this phone.' ;;
esac

wait_for_original_phone() {
    [[ "$identity" != adb:* ]] || fail 'Disconnected. The phone could not be identified. Check the device and restart FarPad.'
    printf '%s\n' 'Disconnected. Waiting up to 20 seconds for the same phone. Press Ctrl-C to cancel.'
    trap 'exit 130' INT
    trap 'exit 143' TERM
    local state observed id recovered
    reconnect_deadline=$((SECONDS + 20))
    while (( SECONDS < reconnect_deadline )); do
        recovered=
        if state=$(adb_query -s "$serial" get-state) && [[ "${state%$'\r'}" == device ]]; then
            if observed=$(device_identity "$serial" "${identity%%:*}"); then
                [[ "$observed" == "$identity" ]] || fail 'The adb serial now belongs to a different phone. Stopping reconnection.'
                if [[ -z "$hardware" || -z "$android" ]]; then
                    recovered=$serial
                elif observed=$(device_identity "$serial" android); then
                    [[ "$observed" == "$android" ]] || fail 'The adb serial now belongs to a different phone. Stopping reconnection.'
                    recovered=$serial
                fi
            fi
        elif [[ -z "$requested" && -n "$hardware" && -n "$android" ]] && list_candidates; then
            for id in "${candidates[@]}"; do
                if same_phone "$id"; then recovered=$id; break; fi
            done
        fi
        if [[ -n "$recovered" && "$recovered" == "$serial" && -n "$boot" ]]; then
            if observed=$(device_identity "$serial" boot); then
                [[ "$observed" == "$boot" ]] || fail 'The phone restarted or this adb serial was reassigned. Check the phone and restart FarPad.'
            else
                recovered=
            fi
        fi
        if [[ -n "$recovered" ]] && (( SECONDS < reconnect_deadline )); then
            serial=$recovered
            reconnect_deadline=0
            trap - INT TERM
            return 0
        fi
        (( SECONDS < reconnect_deadline )) && sleep 1 9>&-
    done
    fail 'The original phone did not return as an authorized device within 20 seconds. Check the connection and restart FarPad.'
}

printf '%s\n' 'On your phone, select the scrcpy display and open the external desktop. Drag the Mac window edges to resize it.'
for attempt in 1 2; do
    if ! result=$("$ADB" -s "$serial" shell am start --display 0 --activity-single-top -W -n io.github.soulteary.farpad/.MainActivity 9>&- 2>&1) ||
            [[ "$result" == *Error* || "$result" == *Exception* || "$result" == *'Status: timeout'* ]]; then
        printf '%s\n' "$result" >&2
        fail 'Could not open FarPad on the phone. Check that the app is installed and adb is connected.'
    fi
    "$scrcpy" --serial "$serial" --new-display --flex-display --no-audio --window-title='FarPad · Android desktop'
    case $? in
        0) exit 0 ;;
        2) [[ "$attempt" == 1 ]] || fail 'Disconnected again after recovery. Check the connection and restart FarPad.' ;;
        *) fail 'Casting failed. Check the scrcpy output above and the adb connection.' ;;
    esac
    wait_for_original_phone
    printf '%s\n' 'The phone is back. Reopening the FarPad window.'
done
