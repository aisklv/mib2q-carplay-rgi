#!/bin/sh
# Cluster-panel gate of the M.I.B. installer (gate_cluster and helpers), on a fake unit:
#  - the panel comes from dmdt gs (terminal MOST / LVDS2), else the cluster coding byte
#    (02 MOST, 03 LVDS), else the enableKombiMap* flag file, which a P4212 unit lacks;
#  - Virtual Cockpit / nothing known -> CLUSTER_KIND=vc, size and hand-edited extras cleared;
#  - Top-Kombi -> CLUSTER_KIND=most with the map window from the card file, else
#    dmdt gd window 33 (flush shim preloaded when shipped), else the previous install;
#  - odd sizes rounded down to even, leading zeros, "W X H" spelling, garbage ignored;
#  - a hanging dmdt is stopped; an unknown size warns and leaves CLUSTER_MAP_SIZE empty;
#  - only the four CLUSTER_* lines of carplay.env change, and the result sources cleanly
#    into the ALTSCREEN_* keys the hook and altscreen_render read.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SRC=$ROOT/install_MoreIncredibleBash/mod/custom.sh
ENV_TEMPLATE=$ROOT/deploy/smartphone_integrator/carplay.env
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
{ echo 'set -u'
  sed -n '/^CLUSTER_HMI_DIR=/p;/^DMDT_BIN=/p;/^CLUSTER_PREADER=/p;/^cluster_query()/,/^}/p;/^cluster_dmdt()/,/^}/p;/^cluster_detect()/,/^}/p;/^CLUSTER_DMDT_LIMIT=/p;/^cluster_size_norm()/,/^}/p;/^cluster_window_from_dm()/,/^}/p;/^gate_cluster()/,/^}/p' "$SRC"
} > "$T/f.sh"
grep -q '^gate_cluster()' "$T/f.sh" && grep -q '^cluster_window_from_dm()' "$T/f.sh" ||
    { echo "FAIL: gate_cluster not found in $SRC"; exit 1; }
# Called right after the carplay.env template is installed, before any patch step can fail.
gate_at=$(grep -n '^            gate_cluster < /dev/null || ' "$SRC" | cut -d: -f1)
patch_at=$(grep -n '^    patch_si || ' "$SRC" | cut -d: -f1)
[ -n "$gate_at" ] && [ -n "$patch_at" ] && [ "$gate_at" -lt "$patch_at" ] ||
    { echo "FAIL: install does not call gate_cluster before the patch steps"; exit 1; }

fail() { echo "FAIL ($1): $2"; exit 1; }

# Fake dmdt: gs prints $T/gs_out, gd prints $T/dm_out; records its preload, can hang.
cat > "$T/dmdt" <<EOF
#!/bin/sh
echo "\$*|\${LD_PRELOAD:-none}" >> "$T/dmdt.log"
[ -f "$T/dm_hang" ] && sleep 30
f=$T/dm_out; [ "\$1" = gs ] && f=$T/gs_out
[ -f "\$f" ] && cat "\$f"
exit 0
EOF
cat > "$T/reader" <<EOF
#!/bin/sh
[ "\$*" = "0 3221356656" ] && [ -f "$T/coding" ] && cat "$T/coding"
exit 0
EOF
chmod +x "$T/dmdt" "$T/reader"

shells=
for s in /bin/ksh /bin/mksh "$(command -v mksh 2>/dev/null)" /bin/sh; do
    [ -n "$s" ] && [ -x "$s" ] && case " $shells " in *" $s "*) ;; *) shells="$shells $s" ;; esac
done

# run <shell> <flag: fpk|most|none> [PREV_CLUSTER_MAP_SIZE] [PREV_SAFE] [PREV_PHYS]
run() {
    sh=$1; flag=$2
    rm -rf "$T/hmi"; mkdir -p "$T/hmi"
    case $flag in
        fpk) : > "$T/hmi/enableKombiMapFPK" ;;
        most) : > "$T/hmi/enableKombiMapMOST" ;;
    esac
    cp "$ENV_TEMPLATE" "$T/carplay.env"
    : > "$T/dmdt.log"
    "$sh" -c ". $T/f.sh
        CLUSTER_HMI_DIR=$T/hmi; DMDT_BIN=$T/dmdt; CLUSTER_PREADER=$T/reader; CLUSTER_DMDT_LIMIT=2
        D=$T/card; RES=$T/res; ENV_FILE=$T/carplay.env
        PREV_CLUSTER_MAP_SIZE='${3:-}'; PREV_CLUSTER_SAFE='${4:-}'; PREV_CLUSTER_PHYS='${5:-}'
        gate_cluster" > "$T/out" 2>&1 || { cat "$T/out"; fail "$sh" "gate_cluster failed ($flag)"; }
    # Nothing but the four CLUSTER_* lines may change.
    grep -v '^export CLUSTER_\(KIND\|MAP_SIZE\|SAFE\|PHYS\)=' "$ENV_TEMPLATE" > "$T/a"
    grep -v '^export CLUSTER_\(KIND\|MAP_SIZE\|SAFE\|PHYS\)=' "$T/carplay.env" > "$T/b"
    cmp -s "$T/a" "$T/b" || fail "$sh" "carplay.env changed outside CLUSTER_* ($flag)"
}
line() { sed -n "s/^export $1=//p" "$T/carplay.env"; }
expect() {   # expect <shell> <kind> <size> <safe> <phys> <what>
    [ "$(line CLUSTER_KIND)" = "$2" ] && [ "$(line CLUSTER_MAP_SIZE)" = "$3" ] &&
    [ "$(line CLUSTER_SAFE)" = "$4" ] && [ "$(line CLUSTER_PHYS)" = "$5" ] ||
        { cat "$T/out"; fail "$1" "$6: got kind=$(line CLUSTER_KIND) size=$(line CLUSTER_MAP_SIZE) safe=$(line CLUSTER_SAFE) phys=$(line CLUSTER_PHYS)"; }
}

for sh in $shells; do
    rm -rf "$T/card" "$T/res" "$T/dm_out" "$T/gs_out" "$T/coding" "$T/dm_hang"; mkdir -p "$T/card" "$T/res"

    # Virtual Cockpit and uncoded clusters: vc, extras from an old Top-Kombi install cleared.
    run "$sh" fpk 800x298 127,0,546,298 152x57
    expect "$sh" vc "" "" "" "FPK"
    grep -q 'Virtual Cockpit' "$T/out" || fail "$sh" "FPK not reported"
    ! grep -q '^gd' "$T/dmdt.log" || fail "$sh" "window size queried on a VC"
    run "$sh" none
    expect "$sh" vc "" "" "" "no cluster map"

    # The first car: P4212 Top-Kombi, no flag file; dmdt gs / gd and the coding as dumped.
    printf 'displaymanager reports the following system information:\n\tnumber of displays: 2\n\n\tdisplay: Main Display\n\tterminal: LVDS1\n\tsize: 1024 x 480\n\tcontext id: 0\n\n\tdisplay: \n\tterminal: MOST\n\tsize: 0 x 0\n\tcontext id: 72\n' > "$T/gs_most"
    sed 's/terminal: MOST/terminal: LVDS2/' "$T/gs_most" > "$T/gs_vc"
    printf '\t33  \tSoftware\t800  x 298 \t\tDISPLAYABLE_KOMBI_MAP_VIEW              \n' > "$T/dm_out"
    cp "$T/gs_most" "$T/gs_out"
    run "$sh" none
    expect "$sh" most 800x298 150,0,500,278 "" "P4212: dmdt gs MOST without a flag"
    # The live display manager wins over the coding and a stale flag, in both directions.
    run "$sh" fpk
    expect "$sh" most 800x298 150,0,500,278 "" "gs MOST over an FPK flag"
    cp "$T/gs_vc" "$T/gs_out"; echo 02010002010004000000 > "$T/coding"
    run "$sh" most
    expect "$sh" vc "" "" "" "gs LVDS2 over coding and flag"
    # dmdt lost its report: the coding byte, then the flag.
    rm -f "$T/gs_out"
    run "$sh" none
    expect "$sh" most 800x298 150,0,500,278 "" "coding 02"
    echo 03010002010004000000 > "$T/coding"
    run "$sh" most
    expect "$sh" vc "" "" "" "coding 03"
    echo 04010002010004000000 > "$T/coding"     # MMI: no cluster map
    run "$sh" none
    expect "$sh" vc "" "" "" "coding 04, no flag"
    rm -f "$T/coding" "$T/dm_out"

    # Card file wins over the display manager; odd height rounded down; spelling tolerated.
    printf '33  Software  800 x 480  2  KOMBI_MAP_VIEW\n' > "$T/dm_out"
    printf '1440 X 455\r\n' > "$T/card/cluster_map_size.txt"
    run "$sh" most "" 127,0,546,298 152x57
    expect "$sh" most 1440x454 127,0,546,298 152x57 "card file"
    grep -q 'from the cluster_map_size.txt' "$T/out" || fail "$sh" "card source not reported"
    ! grep -q '^gd' "$T/dmdt.log" || fail "$sh" "dmdt gd queried although the card names the size"

    # Garbage on the card: warned, display manager used ("W x H" form), shim preloaded.
    printf 'abc\n' > "$T/card/cluster_map_size.txt"
    : > "$T/res/libdmdt_flush.so"
    printf '16  Software  1024 x 480  2  HMI\n33  Software  800 x 299  2  KOMBI_MAP_VIEW\n' > "$T/dm_out"
    run "$sh" most
    expect "$sh" most 800x298 150,0,500,278 "" "display manager"
    grep -q 'cluster_map_size.txt does not hold WxH' "$T/out" || fail "$sh" "garbage card file not warned"
    grep -qx "gd|$T/res/libdmdt_flush.so" "$T/dmdt.log" || fail "$sh" "dmdt gd without the flush shim: $(cat "$T/dmdt.log")"
    rm -f "$T/card/cluster_map_size.txt" "$T/res/libdmdt_flush.so"

    # Compact "WxH" token, no shim shipped: plain dmdt.
    printf '33 KOMBI_MAP_VIEW 800x480 Software\n' > "$T/dm_out"
    run "$sh" most
    expect "$sh" most 800x480 "" "" "display manager, compact size"
    grep -qx 'gd|none' "$T/dmdt.log" || fail "$sh" "unexpected preload: $(cat "$T/dmdt.log")"

    # Window 33 not listed (lost output / map never shown): the previous install's size.
    printf '16  Software  1024 x 480  2  HMI\n133 Software 900 x 300 2 X\n' > "$T/dm_out"
    run "$sh" most 0800x0480 1,2,3,4 100x50
    expect "$sh" most 800x480 1,2,3,4 100x50 "previous install"

    # Hanging dmdt, nothing known: stopped, warned, size empty, still most.
    : > "$T/dm_hang"
    start=$(date +%s)
    run "$sh" most
    end=$(date +%s)
    rm -f "$T/dm_hang"
    [ $((end - start)) -lt 10 ] || fail "$sh" "hanging dmdt not stopped ($((end - start))s)"
    expect "$sh" most "" "" "" "unknown size"
    grep -q 'map window size is unknown' "$T/out" || fail "$sh" "unknown size not warned"

    # Out-of-range sizes are rejected everywhere.
    printf '33 Software 4000 x 480 2 KOMBI_MAP_VIEW\n' > "$T/dm_out"
    run "$sh" most 100x50
    expect "$sh" most "" "" "" "out of range"

    # The written file sources into the ALTSCREEN_* keys.
    printf '33 Software 800 x 298 2 KOMBI_MAP_VIEW\n' > "$T/dm_out"
    run "$sh" most "" 127,0,546,298 152x57
    got=$("$sh" -c ". $T/carplay.env; echo \"\$ALTSCREEN_W \$ALTSCREEN_H \$ALTSCREEN_SAFE \$ALTSCREEN_PHYS_W \$ALTSCREEN_PHYS_H\"")
    [ "$got" = "800 298 127,0,546,298 152 57" ] || fail "$sh" "carplay.env exports '$got'"
    run "$sh" fpk
    got=$("$sh" -c ". $T/carplay.env; echo \"\${ALTSCREEN_W:-unset}\"")
    [ "$got" = unset ] || fail "$sh" "VC exported ALTSCREEN_W=$got"

    # A carplay.env without the cluster lines (older template) is refused untouched.
    grep -v '^export CLUSTER_SAFE=' "$ENV_TEMPLATE" > "$T/carplay.env"
    cp "$T/carplay.env" "$T/before"
    if "$sh" -c ". $T/f.sh; CLUSTER_HMI_DIR=$T/hmi; DMDT_BIN=$T/dmdt; CLUSTER_PREADER=$T/reader; D=$T/card; RES=$T/res
            ENV_FILE=$T/carplay.env; gate_cluster" > "$T/out" 2>&1; then
        fail "$sh" "missing CLUSTER_SAFE accepted"
    fi
    grep -q 'FAILED: missing CLUSTER_SAFE' "$T/out" && cmp -s "$T/before" "$T/carplay.env" ||
        fail "$sh" "carplay.env changed on failure"
    ls "$T"/carplay.env.carplay-new.* >/dev/null 2>&1 && fail "$sh" "temporary file left behind"
    echo "  $sh: PASS"
done
echo "Installer cluster gate (vc/most, card/dmdt/previous size, shim, timeout, carplay.env): PASS"
