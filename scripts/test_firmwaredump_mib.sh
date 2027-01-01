#!/bin/sh
# firmwaredump_MoreIncredibleBash/mod/custom.sh on a fake card and unit: byte-exact copies
# with a matching manifest, secrets and bulky media skipped, an interrupted run continued,
# a missing main file reported, a dead card stopped, and the unit's files left alone.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'chmod -R u+rwx "$T"; rm -rf "$T"' EXIT
fail() { echo "FAIL ($1): $2"; exit 1; }
put() { mkdir -p "$(dirname "$T/unit$1")"; printf '%s\n' "$2" > "$T/unit$1"; }

shells=
for s in /bin/ksh /bin/mksh "$(command -v mksh 2>/dev/null)" /bin/dash /bin/sh; do [ -x "$s" ] && shells="$shells $s"; done
for sh in $shells; do
    rm -rf "$T/card" "$T/unit"; mkdir -p "$T/card"
    cp -R "$ROOT/firmwaredump_MoreIncredibleBash/mod" "$T/card/"
    mkdir -p "$T/unit/ifs"; head -c 300000 /dev/urandom > "$T/unit/ifs/lsd.jxe"
    for f in lib/libairplay.so lib/libdm_modMain.so bin/apps/dio_manager bin/apps/smartphone_integrator bin/apps/btstack; do put "/mnt/app/eso/$f" "$f"; done
    put /mnt/app/armle/lib/dll/devnp-mrvl_wlan-sdiorm.so wifi
    put "/mnt/app/eso/hmi/lsd/jars/a b.jar" jar
    put /mnt/app/eso/hmi/lsd/images/1.png picture
    put /mnt/system/etc/pf.conf pf
    put /mnt/system/etc/shadow secret
    put /mnt/system/etc/client.pem secret
    put /mnt/system/etc/wpa_supplicant.conf secret
    put /mnt/app/eso/hostapd_5g.conf secret
    ln -s libairplay.so "$T/unit/mnt/app/eso/lib/link.so"
    before=$(cd "$T/unit" && find . -type f -exec cksum {} \; | sort)
    O=$T/card/firmware_dump
    dump() { env FD_ROOT="$T/unit" "$sh" "$T/card/mod/custom.sh" > "$T/out" 2>&1; }

    dump || fail "$sh" "run 1: $(tail -3 "$T/out")"
    grep -q '^ALL DONE' "$T/out" || fail "$sh" "no ALL DONE"
    grep -q '^missing     none' "$O/DONE.txt" && grep -q '^failed      0 ' "$O/DONE.txt" || fail "$sh" "$(cat "$O/DONE.txt")"
    cmp -s "$T/unit/ifs/lsd.jxe" "$O/root/ifs/lsd.jxe" || fail "$sh" "lsd.jxe differs"
    [ -f "$O/root/mnt/app/eso/hmi/lsd/jars/a b.jar" ] || fail "$sh" "name with a space lost"
    [ ! -e "$O/root/mnt/system/etc/shadow" ] && [ ! -e "$O/root/mnt/app/eso/hmi/lsd/images/1.png" ] || fail "$sh" "skipped file copied"
    for f in /mnt/system/etc/client.pem /mnt/system/etc/wpa_supplicant.conf /mnt/app/eso/hostapd_5g.conf; do
        [ ! -e "$O/root$f" ] && grep -qx "$f" "$O/skipped.txt" || fail "$sh" "secret copied: $f"
    done
    grep -q 'link.so' "$O/links.txt" || fail "$sh" "link not listed"
    [ "$(wc -l < "$O/manifest.txt")" -eq "$(find "$O/root" -type f | wc -l)" ] || fail "$sh" "manifest count"
    while read -r c s f; do
        [ "$(cksum < "$O/root$f" | tr -s ' ')" = "$c $s" ] || fail "$sh" "manifest mismatch $f"
    done < "$O/manifest.txt"

    # interrupted: one file never finished, a .part left behind
    mv "$O/root/mnt/system/etc/pf.conf" "$O/root/mnt/system/etc/pf.conf.part"; rm "$O/DONE.txt"
    dump || fail "$sh" "run 2"
    grep -q '^copied      1$' "$O/DONE.txt" || fail "$sh" "resume copied more or less than one file"
    [ ! -e "$O/root/mnt/system/etc/pf.conf.part" ] || fail "$sh" ".part left"
    [ "$before" = "$(cd "$T/unit" && find . -type f -exec cksum {} \; | sort)" ] || fail "$sh" "unit changed"

    # other software on the same card: a folder of its own, found again on the next run
    old=$(cksum < "$O/root/mnt/app/eso/bin/apps/btstack")
    put /mnt/app/eso/bin/apps/btstack updated
    dump || fail "$sh" "run after an update"
    cmp -s "$T/unit/mnt/app/eso/bin/apps/btstack" "${O}_2/root/mnt/app/eso/bin/apps/btstack" || fail "$sh" "updated file not dumped"
    [ "$old" = "$(cksum < "$O/root/mnt/app/eso/bin/apps/btstack")" ] || fail "$sh" "old dump changed"
    dump || fail "$sh" "second run after an update"
    grep -q '^copied      0$' "${O}_2/DONE.txt" && [ ! -e "${O}_3" ] || fail "$sh" "new folder not continued"
    rm -rf "${O}_2"

    # a unit without the HMI image: reported, not hidden
    rm -rf "$O"; rm "$T/unit/ifs/lsd.jxe"
    dump || fail "$sh" "run 3"
    grep -q '^missing .*/ifs/lsd.jxe' "$O/DONE.txt" && grep -q WARNING "$T/out" || fail "$sh" "missing image not reported"

    # nothing can be copied any more: stop, and no DONE
    rm -rf "$O"; i=0; while [ $i -lt 30 ]; do put "/mnt/system/etc/f$i" x; i=$((i+1)); done
    dump || fail "$sh" "run 4"
    rm -rf "$O/root" "$O/DONE.txt"; mkdir "$O/root"; chmod 555 "$O/root"
    if [ "$(id -u)" != 0 ]; then
        if dump; then fail "$sh" "dead card not noticed"; fi
        [ ! -e "$O/DONE.txt" ] || fail "$sh" "DONE after a failure"
    fi
    chmod 755 "$O/root"
    echo "firmware dump ($sh): PASS"
done
