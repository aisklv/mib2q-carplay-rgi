#!/bin/sh
# M.I.B. -> Advanced Settings -> Run Custom Script: READ-ONLY dump of how the head unit
# feeds the instrument cluster (DisplayManager displays/contexts/displayables, cluster
# screenshot, video encoder, cluster map coding).  Made for cars WITHOUT a Virtual Cockpit
# whose analog cluster shows the stock navigation map ("Top-Kombi", map sent over MOST),
# for the in-development CarPlay cluster map on that screen.  Works on any MHI2Q.
# QNX 6.5 /bin/sh is ksh (pdksh) - this script stays inside its portable subset.
#
# Nothing on the unit is changed: no file under /mnt/app or /mnt/system is written, no
# coding / persistence / EEPROM write, no service of the unit is started or stopped.  dmdt is used
# only with gs/gd/gc (print) and ts (screenshot to a temporary file in /tmp, which is RAM,
# removed after it is copied).  Never with dc/sc/sb/dm, which change the displays.
# Every command has a time limit, so a hung debug query cannot hold the script.
#
# Each run writes <card>/cluster_dump/NNN/ (001, 002, ...).  Run it in these situations:
#   1. stock navigation without a route, the cluster showing the map (baseline)
#   2. stock navigation with a route, the cluster showing the map and the next maneuver
#   3. CarPlay (USB) connected and a CarPlay map app open on the centre screen
# Each run also takes a short time series (DM context, encoder CPU time, cluster
# screenshots) because the cluster picture changes with the maneuver.
# Copyright (c) 2026 LuKa (@LuKa_dev)
set -u
PATH=/proc/boot:/bin:/usr/bin:/usr/sbin:/sbin:/mnt/app/armle/bin:/mnt/app/armle/usr/bin:/mnt/app/armle/sbin:/mnt/app/armle/usr/sbin
export PATH
unset LD_PRELOAD

case $0 in */*) D=${0%/*} ;; *) D=. ;; esac
D=$(cd "$D" && pwd) || exit 1

# The DisplayManager and the video encoder run on the MMX.  Forward a manual RCC launch.
if [ ! -d /mnt/app/eso/hmi/lsd ] && [ -d /net/mmx/mnt/app/eso/hmi/lsd ]; then
    exec on -f mmx /bin/sh "$D/custom.sh" ${1+"$@"}
fi

ROOTFS=${CD_ROOT:-}                     # host test only: prefix for the unit's file system
TMPD=${CD_TMP:-/tmp}                    # host test only
DMDT=${CD_DMDT:-/eso/bin/apps/dmdt}
[ -x "$DMDT" ] || DMDT=$ROOTFS/mnt/app/eso/bin/apps/dmdt
PREADER=${CD_PREADER:-/eso/bin/dumb_persistence_reader}
[ -x "$PREADER" ] || PREADER=$ROOTFS/mnt/app/eso/bin/dumb_persistence_reader
LIMIT=${CD_LIMIT:-15}                   # seconds per command
# dmdt _exit()s without flushing stdio, so its report into a file can be lost.  The release
# zip (build/clusterdump_<stamp>.zip) ships libdmdt_flush.so beside this script; it is
# preloaded for dmdt only.  A copy of this folder from the repository has no shim.
SHIM=${CD_SHIM:-$D/libdmdt_flush.so}
SAMPLES=${CD_SAMPLES:-4}                # time series: how many samples
INTERVAL=${CD_INTERVAL:-5}              # time series: seconds between samples
CARD=${D%/mod}                          # this script sits in <card>/mod/

# The card may be mounted read-only: remount the mount point that holds it.
can_write() { : > "$1/.cluster_write_test" 2>/dev/null && rm -f "$1/.cluster_write_test"; }
if ! can_write "$CARD"; then
    for m in "$CARD" /fs/sda0 /fs/sdb0 /fs/usb0_0 /net/mmx/fs/sda0 /net/mmx/fs/sdb0 /net/mmx/fs/usb0_0; do
        [ -d "$m/mod" ] || continue
        mount -uw "$m" 2>/dev/null
        can_write "$m" && { CARD=$m; break; }
    done
fi
can_write "$CARD" || { echo "FAILED: card at $CARD is not writable"; exit 1; }
# M.I.B. ships its own reader on the card; use it when the unit's is not where expected.
[ -x "$PREADER" ] || PREADER=$CARD/apps/sbin/dumb_persistence_reader

BASE=$CARD/cluster_dump
mkdir -p "$BASE" || { echo "FAILED mkdir $BASE"; exit 1; }
last=0
for d in "$BASE"/*; do
    v=${d##*/}
    case $v in ''|*[!0-9]*) continue ;; esac
    while :; do case $v in 0?*) v=${v#0} ;; *) break ;; esac; done   # 008 is octal to ksh
    [ "$v" -gt "$last" ] && last=$v
done
n=$((last+1))
case $n in ?) NN=00$n ;; ??) NN=0$n ;; *) NN=$n ;; esac
OUT=$BASE/$NN
mkdir "$OUT" || { echo "FAILED mkdir $OUT"; exit 1; }
echo "custom.sh: saving the cluster dump to $OUT"

# dmdt_q <args...>: dmdt with the flush shim and the unit's library/config paths.  Only
# through run(), which starts it as a background job: the exec replaces that job, so the
# time limit kills dmdt itself.
dmdt_q() {
    if [ -f "$SHIM" ]; then LD_PRELOAD=$SHIM; export LD_PRELOAD; fi
    LD_LIBRARY_PATH=/eso/lib:/lib:/usr/lib; IPL_CONFIG_DIR=/etc/eso/production
    export LD_LIBRARY_PATH IPL_CONFIG_DIR
    exec "$DMDT" "$@"
}

# run <file> <command...>: best effort with a time limit; output and errors into <file>.
run() {
    f=$OUT/$1; shift
    "$@" > "$f" 2>&1 &
    p=$!
    t=0
    stopped=0
    while kill -0 "$p" 2>/dev/null; do
        if [ "$t" -ge "$LIMIT" ]; then
            kill "$p" 2>/dev/null; sleep 1; kill -9 "$p" 2>/dev/null   # TERM can wait on a child
            stopped=1
            echo "(stopped after ${LIMIT}s)" >> "$f"
            break
        fi
        sleep 1
        t=$((t+1))
    done
    wait "$p" 2>/dev/null
    rc=$?
    [ "$rc" -eq 0 ] || echo "(exit $rc)" >> "$f"
}

copy() {   # copy <file...>: whatever exists, into $OUT/files/
    for f in "$@"; do
        [ -f "$ROOTFS$f" ] || continue
        cp "$ROOTFS$f" "$OUT/files/$(echo "${f#/}" | tr / _)" 2>/dev/null
    done
}

HMI=$ROOTFS/mnt/app/eso/hmi
if [ -e "$HMI/enableKombiMapFPK" ]; then MAPMODE="FPK (LVDS cluster map, Virtual Cockpit)"
elif [ -e "$HMI/enableKombiMapMOST" ]; then MAPMODE="MOST (cluster map over MOST, Top-Kombi)"
else MAPMODE="none (no cluster map, RGI-/MMI-Kombi)"
fi
{
    echo "save        $NN"
    echo "date        $(date 2>&1)"
    echo "clustermap  $MAPMODE"
    echo "card        $CARD"
    echo "script      $D/custom.sh"
    if [ -f "$SHIM" ]; then echo "dmdt shim   yes ($SHIM)"; else echo "dmdt shim   no (copy of the repository folder; dmdt reports may be empty)"; fi
} > "$OUT/info.txt"

# ---- DisplayManager: what is declared and what each display shows now (read-only) ----
run dmdt_gs.txt dmdt_q gs
run dmdt_gd.txt dmdt_q gd
run dmdt_gc.txt dmdt_q gc
# A report with no line of its own (only our "(exit N)" / "(stopped ...)" notes) was lost.
for q in gs gd gc; do
    if ! grep -v '^(' "$OUT/dmdt_$q.txt" 2>/dev/null | grep -q .; then
        echo "dmdt $q      EMPTY - output lost (no flush shim?) or dmdt failed" >> "$OUT/info.txt"
    fi
done

# shot <display_id> <png name> <log name>: DM screenshot of one display into $OUT (read-only)
shot() {
    png=$TMPD/cluster_dump_ts_$1.png
    rm -f "$png"
    run "$3.txt" dmdt_q ts "$1" "$png"
    t=0
    while [ "$stopped" = 0 ] && [ ! -s "$png" ] && [ "$t" -lt 3 ]; do sleep 1; t=$((t+1)); done   # the DM writes it async
    if [ -s "$png" ]; then
        cp "$png" "$OUT/$2.png" 2>/dev/null
        echo "saved $2.png" >> "$OUT/$3.txt"
    fi
    rm -f "$png"
}

# ---- screenshots of each display the DM may have (0 = centre, 1/4 = cluster) ----
for id in 0 1 4; do
    shot "$id" "screen_$id" "dmdt_ts_$id"
done

# ---- cluster coding and the processes that feed the cluster ----
run cluster_coding.txt "$PREADER" 0 3221356656
run videoovermost_gate.txt "$PREADER" -O 412 -L 1 28442848 100   # videoovermost.sh reads this
run hmi_ls.txt ls -la "$HMI"
run mlb_ls.txt ls -la /dev/mlb
run pidin_ar.txt pidin ar
run pidin_info.txt pidin info
run ves_args.txt pidin -p videoencoderservice arguments
run ves_mem.txt pidin -p videoencoderservice mem
run sloginfo.txt sloginfo
run sloginfo_rcc.txt on -f rcc sloginfo                 # the MOST stack runs on the RCC
run tmp_ls.txt ls -la "$TMPD/"

# ---- firmware identity: train (ASCII bytes) and the RCC version list ----
run e2p_train.txt on -f rcc /usr/apps/modifyE2P r 3A0 19
run e2p_mu.txt on -f rcc /usr/apps/modifyE2P r 3B9 4

# ---- CarPlay: does the hook fit this train's CarPlay library (the release was verified on
#      210.81; the installer's binary patches check offsets), and the firewall's CarPlay lines ----
AIRPLAY=/mnt/app/eso/lib/libairplay.so
run airplay_lib.txt ls -l "$ROOTFS$AIRPLAY" "$ROOTFS$AIRPLAY.carplay-stock"
run airplay_cksum.txt cksum "$ROOTFS$AIRPLAY" "$ROOTFS$AIRPLAY.carplay-stock"
PFD=$ROOTFS/mnt/system/etc
run pf_carplay.txt grep -n -i -e carplay -e 6031 "$PFD/pf.conf" "$PFD/pf.ecm0.conf" "$PFD/pf.mlan0.conf" "$PFD/pf.ppp0.conf"

# ---- When the CarPlay mod is installed: what it decided about this cluster (platform path,
#      geometry, contexts, frame rate), from its own logs in RAM.  Only these lines are kept. ----
HOOKS=$ROOTFS/mnt/app/root/hooks
if [ -f "$HOOKS/carplay.env" ]; then
    echo "carplay mod installed ($(sed -n 's/^export CLUSTER_KIND=//p' "$HOOKS/carplay.env" 2>/dev/null))" >> "$OUT/info.txt"
    run carplay_cluster_log.txt grep -h -E 'cluster platform:|cluster geometry|cluster -> ctx|MOST|context drift|ctx [0-9]+ pending|sink open|Screen/EGL open' \
        "$TMPD/carplay_java.log" "$TMPD/carplay_hook.log" "$TMPD/altscreen_render.log"
else
    echo "carplay mod not installed" >> "$OUT/info.txt"
fi

mkdir "$OUT/files"
copy /mnt/app/root/hooks/carplay.env \
     /mnt/persist/carplay/cluster_fps \
     /proc/boot/qcdisplaycfg_MMX2.xml \
     /mnt/system/etc/eso/production/smartphone_integrator.json \
     /mnt/app/eso/hmi/version.properties \
     /mnt/app/eso/hmi/TTVersion.properties \
     /net/rcc/dev/shmem/version.txt \
     /mnt/system/etc/eso/production/displaymanager.json \
     /mnt/system/etc/eso/presets/displaymanager.json \
     /mnt/system/etc/eso/production/videoencoderservice.json \
     /mnt/system/etc/eso/presets/videoencoderservice.json \
     /mnt/system/etc/eso/production/videoovermost.json \
     /mnt/system/etc/eso/production/dio_manager.json

# ---- navigation's cluster renderer configs (widget size per KOMO view style), the
#      display/graphics configs and the stock cluster-coding scripts: found, not guessed ----
L0=$LIMIT; LIMIT=60                     # a walk of the navigation tree takes a while
run nav_find.txt find "$ROOTFS/mnt/app/navigation" "$ROOTFS/mnt/app/eso" "$ROOTFS/mnt/system/etc" \
    -name komoviewstyle.conf -o -name mapprefs.xml -o -name 'graphics*.conf' \
    -o -name 'clusterCoding*' -o -name 'videoovermost.sh' -o -name 'displaymanager*.json' \
    -o -name 'qcdisplaycfg*'
LIMIT=$L0
while read -r f; do
    case $f in /*) ;; *) continue ;; esac   # skip find's error lines and "(exit N)"
    [ -f "$f" ] || continue
    rel=${f#$ROOTFS}
    cp "$f" "$OUT/files/$(echo "${rel#/}" | tr / _)" 2>/dev/null
done < "$OUT/nav_find.txt"

# ---- time series: the cluster context and picture change with the maneuver (KDK pop-up,
#      map zoom), and the encoder's CPU time shows whether it is streaming right now ----
mkdir "$OUT/series"
echo "time series: $SAMPLES samples, ${INTERVAL}s apart"
i=1
while [ "$i" -le "$SAMPLES" ]; do
    run "series/${i}_date.txt" date
    run "series/${i}_dmdt_gs.txt" dmdt_q gs
    run "series/${i}_ves_times.txt" pidin -p videoencoderservice times
    shot 1 "series/${i}_screen_1" "series/${i}_dmdt_ts_1"
    shot 4 "series/${i}_screen_4" "series/${i}_dmdt_ts_4"
    [ "$i" -lt "$SAMPLES" ] && sleep "$INTERVAL"
    i=$((i+1))
done

sync
echo "DONE: $OUT"
echo "Nothing on the unit was changed.  Run again in the next situation (nav map / nav route / CarPlay)."
