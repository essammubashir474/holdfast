#!/system/bin/sh
# Holdfast, one-time setup. Runs on the phone as the adb shell user:
#
#     adb shell sh /sdcard/Android/data/com.essam.holdfast/files/setup.sh
#
# It gives Holdfast the permissions only the owner of a phone can give, and exempts Holdfast, the
# apps chosen in it, and Google's message service from battery saving. Nothing else. It can be run
# again at any time, for example after choosing more apps. To take everything back:
#
#     adb shell sh /sdcard/Android/data/com.essam.holdfast/files/setup.sh undo

P=com.essam.holdfast
U=$(am get-current-user 2>/dev/null); U=${U:-0}
LISTENER=$P/$P.guard.NotificationWatch
MODE=${1:-do}
# The chosen apps, one "package user" per line, written by Holdfast.
KEPT=/sdcard/Android/data/$P/files/kept.txt
# Every change to other apps, so that "undo" can take back exactly those.
CHANGES=/data/local/tmp/holdfast.changes
# What the switch "Mail at once, too" in Holdfast writes.
NO_DOZE=light_after_inactive_to=2592000000,inactive_to=2592000000,quick_doze_delay_to=2592000000

say() { echo "$1"; }

# grant <permission> <what it is for>
grant() {
    if pm grant --user "$U" $P "$1" 2>/dev/null; then
        case "$(dumpsys package $P 2>/dev/null | grep "$1: granted=" | head -n 1)" in
            *granted=true*) say "ok    $2" ;;
            *) say "??    $2 (the phone said yes, but it is not there)"; FAILED=1 ;;
        esac
    else
        [ "$3" = optional ] || { say "FAIL  $2"; FAILED=1; }
    fi
}

note() { grep -qxF "$1" $CHANGES 2>/dev/null || echo "$1" >>$CHANGES; }
# is <number> <list>: whether it is in there
is() { case " $2 " in *" $1 "*) true ;; *) false ;; esac; }

# free <package> <user>: no battery saving, no background ban, no data saver
free() {
    case "$IDLE" in
        *"user,$1,"*|*"system,$1,"*) ;;
        *) cmd deviceidle whitelist "+$1" >/dev/null 2>&1 </dev/null && note "idle $1" ;;
    esac
    ops=$(cmd appops get --user "$2" "$1" 2>/dev/null </dev/null)
    for op in RUN_IN_BACKGROUND RUN_ANY_IN_BACKGROUND; do
        for mode in ignore deny; do
            case "$ops" in
                *"$op: $mode"*) cmd appops set --user "$2" "$1" $op allow </dev/null && note "op $2 $1 $op $mode" ;;
            esac
        done
    done
    uid=$(cmd package list packages -U --user "$2" "$1" 2>/dev/null </dev/null | grep -F "package:$1 uid:" | head -n 1)
    uid=${uid##*uid:}; uid=${uid%%,*}
    if [ -n "$uid" ] && ! is "$uid" "$DATA"; then
        # Adding it here takes it off the list of apps without background data, if it was on it.
        if is "$uid" "$NODATA"; then was=nodata; else was=data; fi
        cmd netpolicy add restrict-background-whitelist "$uid" >/dev/null 2>&1 </dev/null && note "$was $uid"
    fi
}

if [ "$(id -u)" != 2000 ] && [ "$(id -u)" != 0 ]; then
    say "Start this through adb, not from an app."
    exit 1
fi

if [ "$MODE" = undo ]; then
    DOZE=
    if [ -f $CHANGES ]; then
        while read -r what a b c d; do
            case "$what" in
                idle) cmd deviceidle whitelist "-$a" >/dev/null 2>&1 </dev/null ;;
                op) cmd appops set --user "$a" "$b" "$c" "$d" 2>/dev/null </dev/null ;;
                data) cmd netpolicy remove restrict-background-whitelist "$a" >/dev/null 2>&1 </dev/null ;;
                nodata) cmd netpolicy add restrict-background-blacklist "$a" >/dev/null 2>&1 </dev/null ;;
                doze) DOZE=$a ;;
            esac
        done <$CHANGES
        rm -f $CHANGES
    fi
    if [ "$(settings get global device_idle_constants 2>/dev/null)" = "$NO_DOZE" ]; then
        if [ -n "$DOZE" ]; then
            settings put global device_idle_constants "$DOZE"
        else
            settings delete global device_idle_constants >/dev/null
        fi
    fi
    if pm path --user "$U" $P >/dev/null 2>&1; then
        for p in SET_PROCESS_LIMIT DUMP PACKAGE_USAGE_STATS INTERACT_ACROSS_USERS WRITE_SECURE_SETTINGS; do
            pm revoke --user "$U" $P android.permission.$p 2>/dev/null
        done
        cmd notification disallow_listener $LISTENER "$U" 2>/dev/null
        # One by one: "appops reset" leaves some of these untouched.
        for op in GET_USAGE_STATS ACCESS_RESTRICTED_SETTINGS AUTO_REVOKE_PERMISSIONS_IF_UNUSED; do
            cmd appops set --user "$U" $P $op default 2>/dev/null
        done
    fi
    say "Done. Restart the phone once, then everything is as it was before the setup."
    say "If you did the setup on the phone itself, you can also remove \"Holdfast\" there under"
    say "Developer options > Wireless debugging > Paired devices."
    exit 0
fi

if ! pm path --user "$U" $P >/dev/null 2>&1; then
    say "Holdfast is not installed for user $U."
    exit 1
fi

FAILED=0
say "Setting up Holdfast for user $U"
grant android.permission.SET_PROCESS_LIMIT     "hold apps"
grant android.permission.DUMP                  "see which apps are running, and wake them"
grant android.permission.PACKAGE_USAGE_STATS   "notice at once when one ends"
grant android.permission.INTERACT_ACROSS_USERS "look after the work profile too" optional
grant android.permission.WRITE_SECURE_SETTINGS "set itself up again without a computer" optional
grant android.permission.POST_NOTIFICATIONS    "show that it is working" optional
# Only some phones know these two.
grant com.android.permission.GET_INSTALLED_APPS          "list your apps" optional
grant com.hihonor.android.powerkit.permission.BIND       "talk to Honor's battery manager" optional

# Usage access is a switch of its own on top of the permission.
cmd appops set --user "$U" $P GET_USAGE_STATS allow 2>/dev/null

# Notification access: how it measures delays, and what keeps the system holding on to it.
cmd appops set --user "$U" $P ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null
if cmd notification allow_listener $LISTENER "$U" 2>/dev/null; then
    say "ok    measure how late notifications are"
else
    say "FAIL  measure how late notifications are"; FAILED=1
fi
cmd appops set --user "$U" $P AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>/dev/null

# Holdfast has to survive before it can help anybody else.
IDLE=$(cmd deviceidle whitelist 2>/dev/null)
DATA=$(cmd netpolicy list restrict-background-whitelist 2>/dev/null)
NODATA=$(cmd netpolicy list restrict-background-blacklist 2>/dev/null)
free $P "$U"
am set-standby-bucket --user "$U" $P active 2>/dev/null
case "$(cmd deviceidle whitelist 2>/dev/null)" in
    *"user,$P,"*) say "ok    keep running while the phone sleeps" ;;
    *) say "FAIL  keep running while the phone sleeps"; FAILED=1 ;;
esac

# The line over which nearly every app gets its messages. Phones made for China may not spare it.
for g in com.google.android.gms com.google.android.gsf; do
    pm path $g >/dev/null 2>&1 && free $g 0
done

# The switch in Holdfast may replace this later. Then "undo" has to know what was there.
old=$(settings get global device_idle_constants 2>/dev/null)
case "$old" in
    ""|null|"{null}"|"$NO_DOZE"|*" "*) ;;
    *) grep -q "^doze " $CHANGES 2>/dev/null || echo "doze $old" >>$CHANGES ;;
esac

count=0
if [ -f "$KEPT" ]; then
    while read -r pkg user rest; do
        # Package names and numbers only: whatever else might be in there is not for us.
        case "$pkg" in ""|*[!A-Za-z0-9._]*) continue ;; esac
        case "$user" in ""|*[!0-9]*) continue ;; esac
        free "$pkg" "$user"
        count=$((count + 1))
    done <"$KEPT"
fi
[ $count -gt 0 ] && say "ok    no battery saving for the apps you chose ($count)"

# Tell the guard, so that it goes on with what it was just given.
am broadcast --user "$U" -n $P/.guard.StartReceiver -a $P.SETUP_DONE --include-stopped-packages >/dev/null 2>&1

if [ $FAILED = 0 ]; then
    say "Done. You can unplug the phone."
else
    say "Some steps did not work, see above."
fi
exit $FAILED
