#!/bin/sh
# M.I.B. -> Advanced Settings -> Run Custom Script (Run individual script on V3.7.1 and
# older): copies the stock software the CarPlay mod depends on from a running MHI2Q unit to
# the SD card, so a firmware without an update archive can be checked on a computer.
# M.I.B.'s own Advanced backup does not save the HMI image (/ifs/lsd.jxe); this does.
#
# The unit is only read: nothing outside the card is written, no service is touched.
# This is not a backup that can be flashed back.
#
# Output: <card>/firmware_dump/ (_2, _3... for other software)  root/<path on the unit>, manifest.txt (cksum of every
# source file), unit.txt, links.txt, skipped.txt, failed.txt, info.txt, and DONE.txt at the very end.
# An interrupted run continues where it stopped: finished files are not copied again.
# QNX 6.5 /bin/sh is ksh (pdksh) - this script stays inside its portable subset.
set -u
PATH=/proc/boot:/bin:/usr/bin:/usr/sbin:/sbin:/mnt/app/armle/bin:/mnt/app/armle/usr/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/sbin
export PATH
unset LD_PRELOAD

case $0 in */*) D=${0%/*} ;; *) D=. ;; esac
D=$(cd "$D" && pwd) || exit 1

# The files live on the MMX.  Forward a manual RCC launch.
if [ ! -d /mnt/app/eso/hmi/lsd ] && [ -d /net/mmx/mnt/app/eso/hmi/lsd ]; then
    exec on -f mmx /bin/sh "$D/custom.sh" ${1+"$@"}
fi

SRC=${FD_ROOT:-}                        # host test only: prefix for the unit's file system
CARD=${D%/mod}                          # this script sits in <card>/mod/

# The card may be mounted read-only: remount the mount point that holds it.
can_write() { : > "$1/.fwdump_write_test" 2>/dev/null && rm -f "$1/.fwdump_write_test"; }
if ! can_write "$CARD"; then
    for m in "$CARD" /fs/sda0 /fs/sdb0 /fs/usb0_0 /net/mmx/fs/sda0 /net/mmx/fs/sdb0 /net/mmx/fs/usb0_0; do
        [ -d "$m/mod" ] || continue
        mount -uw "$m" 2>/dev/null
        can_write "$m" && { CARD=$m; break; }
    done
fi
can_write "$CARD" || { echo "FAILED: card at $CARD is not writable"; exit 1; }

# What the mod replaces, patches or hooks.  These go first; DONE.txt reports a missing one.
NEEDED="/ifs/lsd.jxe
/mnt/app/eso/lib/libairplay.so
/mnt/app/eso/lib/libdm_modMain.so
/mnt/app/eso/bin/apps/dio_manager
/mnt/app/eso/bin/apps/smartphone_integrator
/mnt/app/eso/bin/apps/btstack
/mnt/app/armle/lib/dll/devnp-mrvl_wlan-sdiorm.so"
# Then whole folders: the rest of the HMI, its bundles, all libraries they link to, configs.
FOLDERS="/ifs
/mnt/app/eso
/mnt/app/armle
/mnt/app/usr/lib
/mnt/app/root/lib-target
/mnt/system/etc
/proc/boot"
SINGLE="/sbin/io-pkt-v6-hc
/mnt/app/img_ver.txt
/net/rcc/dev/shmem/version.txt"

# Finished files are kept on a re-run, so a folder must hold one software state only: unit.txt
# has the checksums of the main files.  Another firmware (an update, another car, the mod
# installed since) or a folder without unit.txt gets a folder of its own.
echo "Checking the firmware (up to a minute)"
UNIT=$(for f in $NEEDED /mnt/app/img_ver.txt; do
    [ -f "$SRC$f" ] && echo "$(cksum < "$SRC$f" 2>/dev/null) $f"
done)
[ -n "$UNIT" ] || { echo "FAILED: none of the main files can be read"; exit 1; }
n=1
while :; do
    OUT=$CARD/firmware_dump; [ "$n" = 1 ] || OUT=${OUT}_$n
    [ -d "$OUT" ] || break
    [ -f "$OUT/unit.txt" ] && [ "$(cat "$OUT/unit.txt")" = "$UNIT" ] && break
    n=$((n+1))
done
[ "$n" = 1 ] || echo "The card holds a dump of other software: using ${OUT##*/}"
mkdir -p "$OUT/root" && echo "$UNIT" > "$OUT/unit.txt" || { echo "FAILED mkdir $OUT"; exit 1; }
rm -f "$OUT/DONE.txt" "$OUT/failed.txt" "$OUT/links.txt" "$OUT/skipped.txt"
: > "$OUT/failed.txt"; : > "$OUT/links.txt"; : > "$OUT/skipped.txt"

copied=0; kept=0; failed=0; row=0

# copy_one <path on the unit>: checksum the source, copy under a temporary name, rename.  So
# a file under its final name was copied completely and is in the manifest.
# cat, not cp: cp may also fail on modes that a FAT card cannot hold.
copy_one() {
    src=$SRC$1; dst=$OUT/root$1
    if [ -f "$dst" ]; then kept=$((kept+1)); return 0; fi
    dir=${dst%/*}
    [ -d "$dir" ] || mkdir -p "$dir" 2>/dev/null
    if sum=$(cksum < "$src" 2>/dev/null) && cat "$src" > "$dst.part" 2>/dev/null &&
       echo "$sum $1" >> "$OUT/manifest.txt" && mv -f "$dst.part" "$dst" 2>/dev/null; then
        copied=$((copied+1)); row=0
        case $copied in *00) echo "  $copied files copied, still working - DO NOT LEAVE" ;; esac
        return 0
    fi
    rm -f "$dst.part" 2>/dev/null
    failed=$((failed+1)); row=$((row+1))
    echo "$1" >> "$OUT/failed.txt"
    if [ "$row" -ge 20 ]; then
        sync
        echo "FAILED: 20 files in a row could not be copied (card full or removed?)"
        exit 1
    fi
    return 1
}

echo "Copying the unit's software to $OUT"
echo "This can take 10-30 minutes.  DO NOT LEAVE this screen and do not"
echo "remove the card until you see: ALL DONE"
{
    echo "date        $(date 2>&1)"
    echo "script      $D/custom.sh"
    echo "system      $(uname -a 2>&1)"
} > "$OUT/info.txt"
df -k > "$OUT/df.txt" 2>&1

echo "1/3 main files"
for f in $NEEDED $SINGLE; do
    [ -f "$SRC$f" ] || continue
    echo "  $f"
    copy_one "$f"
done
sync

echo "2/3 folders"
for d in $FOLDERS; do
    [ -d "$SRC$d" ] || { echo "no folder $d" >> "$OUT/skipped.txt"; continue; }
    echo "  $d"
    find "$SRC$d" -type l -exec ls -l {} \; >> "$OUT/links.txt" 2>/dev/null    # FAT has no links
    find "$SRC$d" -type f > "$OUT/list.txt" 2>/dev/null
    while IFS= read -r f; do
        f=${f#$SRC}
        case $f in
            # pictures, 3D scenes, fonts, sounds, logs: large and not needed for the check
            */hmi/lsd/images/*|*/hmi/lsd/kzbs/*|*/hmi/lsd/ext_logs/*|*/hmi/fonts/*|*/hmi/splashscreen/*|*/hmi/graphics/*.mcf|*.pdf|*.wav|*.mp3)
                echo "$f" >> "$OUT/skipped.txt"; continue ;;
            # secrets of this unit: passwords, private keys, Wi-Fi configs
            */shadow|*/shadow.*|*/passwd|*/ssh_host_*|*/.ssh/*|*.key|*.pk8|*.p12|*.pfx|*.pem|*.psk|*/wpa_supplicant*.conf*|*/hostapd*.conf*|*/wpa*.conf|*/wireless_carplay.env)
                echo "$f" >> "$OUT/skipped.txt"; continue ;;
        esac
        copy_one "$f"
    done < "$OUT/list.txt"
    sync
done
rm -f "$OUT/list.txt"

echo "3/3 checking"
missing=
for f in $NEEDED; do [ -f "$OUT/root$f" ] || missing="$missing $f"; done
sync
{
    echo "copied      $copied"
    echo "kept        $kept (from an earlier run)"
    echo "failed      $failed (failed.txt)"
    echo "missing     ${missing:-none}"
} > "$OUT/DONE.txt"
sync
echo ""
cat "$OUT/DONE.txt"
[ -z "$missing" ] || echo "WARNING: main files are missing - send the card as it is"
echo "ALL DONE - you can leave this screen and remove the card"
