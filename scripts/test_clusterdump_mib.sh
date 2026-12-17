#!/bin/sh
# clusterdump_MoreIncredibleBash/mod/custom.sh on a fake card and unit: numbered saves,
# MOST map mode detected, dmdt only queried with gs/gd/gc/ts, async screenshots copied and
# the temporary PNG removed, a hanging dmdt stopped by the time limit, and nothing written
# outside the card and the temporary dir; the dmdt flush shim beside the script is preloaded
# for dmdt only, its absence is recorded, and an empty dmdt report is flagged in info.txt;
# the CarPlay library is identified, the firewall's CarPlay lines and (mod installed) only the
# cluster lines of the mod's logs are kept, plus carplay.env, cluster_fps and the panel config.
# Every POSIX/ksh shell here (QNX 6.5 /bin/sh is pdksh).
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail() { echo "FAIL ($1): $2"; exit 1; }

cat > "$T/dmdt" <<'EOF'
#!/bin/sh
echo "$*|${LD_PRELOAD:-none}" >> "$CD_TEST_LOG"
case $1 in
    gs) echo "terminal: LVDS2"; echo "context id: 72" ;;
    gd) [ -n "${CD_TEST_EMPTY_GD:-}" ] || echo "displaymanager knows 7 displayables:" ;;
    gc) echo "displaymanager knows 87 contexts:" ;;
    ts) case $2 in
            0) (sleep 1; echo png0 > "$3") & ;;      # written async, after dmdt returns
            1) echo png1 > "$3" ;;
            4) sleep 30 ;;                           # hangs: must be stopped
        esac ;;
    *) echo "forbidden command $1"; exit 9 ;;
esac
EOF
printf '#!/bin/sh\necho "reader $*"\n' > "$T/reader"
chmod +x "$T/dmdt" "$T/reader"

shells=
for s in /bin/ksh /bin/mksh "$(command -v mksh 2>/dev/null)" /bin/dash /bin/sh; do [ -x "$s" ] && shells="$shells $s"; done
for sh in $shells; do
    rm -rf "$T/card" "$T/unit" "$T/tmp" "$T/log"; mkdir -p "$T/card" "$T/tmp" "$T/unit/mnt/app/eso/hmi" "$T/unit/mnt/system/etc/eso/production" "$T/unit/mnt/app/navigation/resources/app/au/nar/pcconfig"
    echo 'KVS_Most 800 252' > "$T/unit/mnt/app/navigation/resources/app/au/nar/pcconfig/komoviewstyle.conf"
    cp -R "$ROOT/clusterdump_MoreIncredibleBash/mod" "$T/card/"
    : > "$T/unit/mnt/app/eso/hmi/enableKombiMapMOST"
    echo v > "$T/unit/mnt/app/eso/hmi/version.properties"
    echo '{}' > "$T/unit/mnt/system/etc/eso/production/displaymanager.json"
    mkdir -p "$T/unit/mnt/app/eso/lib" "$T/unit/mnt/app/root/hooks" "$T/unit/mnt/persist/carplay" "$T/unit/proc/boot"
    echo airplay-210.81 > "$T/unit/mnt/app/eso/lib/libairplay.so"
    printf 'pass in quick on ecm0\npass in quick on carplay0 proto tcp from any to any port 6031\n' > "$T/unit/mnt/system/etc/pf.conf"
    printf 'export CLUSTER_KIND=most\nexport CLUSTER_MAP_SIZE=800x480\n' > "$T/unit/mnt/app/root/hooks/carplay.env"
    echo 20 > "$T/unit/mnt/persist/carplay/cluster_fps"
    echo '<display name="Audi 1440x542 Kombi panel"/>' > "$T/unit/proc/boot/qcdisplaycfg_MMX2.xml"
    printf 'W DisplayManager cluster platform: kombiType=2 sysConst(541)=1 carplayCtx=true path=most\nI bt paired with iPhone of Somebody\nI AltScreen cluster -> ctx 81 (active=true)\n' > "$T/tmp/carplay_java.log"
    printf 'W altscreen cluster geometry: custom window 800x480\n' > "$T/tmp/carplay_hook.log"
    before=$(find "$T/unit" -type f | sort | xargs cksum)
    : > "$T/card/mod/libdmdt_flush.so"          # run 1: the release zip, shim beside the script
    start=$(date +%s)
    env CD_ROOT="$T/unit" CD_TMP="$T/tmp" CD_DMDT="$T/dmdt" CD_PREADER="$T/reader" CD_LIMIT=2 CD_SAMPLES=2 CD_INTERVAL=0 CD_TEST_LOG="$T/log" \
        "$sh" "$T/card/mod/custom.sh" > /dev/null || fail "$sh" "run 1"
    # Three hanging screenshots (ts 4 sleeps 30 s) at a 2 s limit: the run must not wait them out
    # (~35 queries at a 1 s poll take 15-45 s; waiting out the three hangs adds about 90 s).
    [ $(( $(date +%s) - start )) -lt 75 ] || fail "$sh" "hanging dmdt held the dump $(( $(date +%s) - start ))s"
    cp "$T/log" "$T/log1"
    rm -f "$T/card/mod/libdmdt_flush.so"         # run 2: a repository copy, and gd prints nothing
    env CD_ROOT="$T/unit" CD_TMP="$T/tmp" CD_DMDT="$T/dmdt" CD_PREADER="$T/reader" CD_LIMIT=2 CD_SAMPLES=2 CD_INTERVAL=0 CD_TEST_LOG="$T/log" \
        CD_TEST_EMPTY_GD=1 "$sh" "$T/card/mod/custom.sh" > /dev/null || fail "$sh" "run 2"
    O=$T/card/cluster_dump/001
    O2=$T/card/cluster_dump/002
    grep -q "dmdt shim   yes" "$O/info.txt" && grep -q 'dmdt shim   no' "$O2/info.txt" || fail "$sh" "shim presence not recorded"
    ! grep -v "|$T/card/mod/libdmdt_flush.so\$" "$T/log1" | grep -q . || fail "$sh" "run 1 dmdt without the shim: $(grep -v libdmdt_flush "$T/log1" | head -1)"
    grep -q 'dmdt gd      EMPTY' "$O2/info.txt" && ! grep -q 'EMPTY' "$O/info.txt" ||
        fail "$sh" "empty dmdt report not flagged (or flagged wrongly)"
    ! grep -q 'dmdt gs      EMPTY' "$O2/info.txt" || fail "$sh" "non-empty gs flagged"
    grep -q 'airplay-210.81' "$O/airplay_lib.txt" 2>/dev/null || grep -q 'libairplay.so' "$O/airplay_lib.txt" || fail "$sh" "libairplay not listed"
    grep -q 'libairplay.so$' "$O/airplay_cksum.txt" || fail "$sh" "libairplay checksum missing: $(cat "$O/airplay_cksum.txt")"
    grep -q 'port 6031' "$O/pf_carplay.txt" && ! grep -q 'quick on ecm0' "$O/pf_carplay.txt" || fail "$sh" "pf CarPlay lines wrong"
    grep -q 'carplay mod installed (most)' "$O/info.txt" || fail "$sh" "installed mod not recorded"
    grep -q 'path=most' "$O/carplay_cluster_log.txt" && grep -q 'custom window 800x480' "$O/carplay_cluster_log.txt" &&
        grep -q 'cluster -> ctx 81' "$O/carplay_cluster_log.txt" || fail "$sh" "cluster log lines missing"
    ! grep -q 'iPhone' "$O/carplay_cluster_log.txt" || fail "$sh" "unrelated (private) log line copied"
    [ -f "$O/files/mnt_app_root_hooks_carplay.env" ] && [ "$(cat "$O/files/mnt_persist_carplay_cluster_fps")" = 20 ] &&
        [ -f "$O/files/proc_boot_qcdisplaycfg_MMX2.xml" ] || fail "$sh" "mod/panel files not copied"
    [ -d "$T/card/cluster_dump/002" ] || fail "$sh" "second save not numbered 002"
    grep -q 'clustermap  MOST' "$O/info.txt" || fail "$sh" "MOST map mode not detected"
    grep -q 'context id: 72' "$O/dmdt_gs.txt" && grep -q 'reader 0 3221356656' "$O/cluster_coding.txt" || fail "$sh" "queries missing"
    [ "$(cat "$O/screen_0.png")" = png0 ] && [ "$(cat "$O/screen_1.png")" = png1 ] || fail "$sh" "screenshots not saved"
    [ ! -e "$O/screen_4.png" ] && grep -q 'stopped after 2s' "$O/dmdt_ts_4.txt" || fail "$sh" "hanging dmdt not stopped"
    [ -f "$O/files/mnt_app_eso_hmi_version.properties" ] && [ -f "$O/files/mnt_system_etc_eso_production_displaymanager.json" ] || fail "$sh" "configs not copied"
    [ -f "$O/files/mnt_app_navigation_resources_app_au_nar_pcconfig_komoviewstyle.conf" ] || fail "$sh" "komoviewstyle.conf not found and copied"
    grep -q 'context id: 72' "$O/series/2_dmdt_gs.txt" && [ "$(cat "$O/series/1_screen_1.png")" = png1 ] || fail "$sh" "time series missing"
    [ ! -e "$O/series/3_dmdt_gs.txt" ] || fail "$sh" "more samples than CD_SAMPLES"
    grep -q 'reader -O 412 -L 1 28442848 100' "$O/videoovermost_gate.txt" || fail "$sh" "videoovermost gate not read"
    ! grep -vqE '^(gs|gd|gc|ts [014] [^|]*)\|' "$T/log" || fail "$sh" "dmdt called with: $(grep -vE '^(gs|gd|gc|ts)' "$T/log" | head -1)"
    [ "$(grep -c '|none$' "$T/log")" -gt 0 ] && [ "$(grep -c 'libdmdt_flush' "$T/log")" = "$(wc -l < "$T/log1" | tr -d ' ')" ] ||
        fail "$sh" "shim preloaded in run 2 or missing in run 1"
    [ "$before" = "$(find "$T/unit" -type f | sort | xargs cksum)" ] || fail "$sh" "unit files changed"
    sleep 1
    [ -z "$(ls "$T/tmp" | grep -v -e '^carplay_java.log$' -e '^carplay_hook.log$')" ] ||
        fail "$sh" "temporary files left: $(ls "$T/tmp")"
done
echo "cluster dump M.I.B.: read-only, numbered saves, MOST mode, async screenshots, time series, nav configs, time limit, dmdt shim/empty report, CarPlay lib/pf/mod cluster lines:$shells PASS"
