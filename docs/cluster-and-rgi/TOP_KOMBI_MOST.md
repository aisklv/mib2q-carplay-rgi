# Top-Kombi over MOST: CarPlay cluster map plan

*Work in progress on branch `cluster-dump-mib`: how to put the CarPlay cluster map on an analog Top-Kombi (colour display between the dials, stock map sent over MOST), what [MacsInSpace/mib-cluster-map](https://github.com/MacsInSpace/mib-cluster-map) does on the Harman MHI2 units, and what has to change here. Nothing below is car-tested on MHI2Q yet.*

---

## 📋 Status

- Target car: Audi A4 B9 with an analog cluster and a colour display that shows the stock navigation map, `MHI2Q_ER_AUG22_P4212_MU1177`. That train is not in the installer's verified list (`install_MoreIncredibleBash/mod/custom.sh:1099`).
- Waiting for three cluster dumps from that car (`clusterdump_MoreIncredibleBash`: nav map without a route, with a route, CarPlay by cable).
- Done in code (plan steps 1–5, host-tested, not car-tested): MOST contexts, the 10 fps rate (file override), stock rate writes held off, the release to the last stock context and rate, the cluster geometry from `carplay.env`, and the installer gate that writes it. Step 6 (the `dmdt` shim) is in code too, built and packaged but not yet run on a unit; step 7 (dump additions) is done too. A card made from a release has the shim; with a plain copy of the repository folders `dmdt gd` at install may come back empty, so put the window size in `mod/cluster_map_size.txt` on the card. **[code]** for our tree, **[mcm]** for mib-cluster-map's tree and docs.

## 🔍 How mib-cluster-map does it (Harman MHI2, not MHI2Q)

```text
iPhone stream 111 (H.264, TCP 6031, pf rule on carplay0)
 -> hook in dio_manager (harman-f's altscreen hook, LD_PRELOAD) -> 127.0.0.1:19820
 -> stream-player decodes (ffmpeg or nvmedia) and draws into its own displayable 3
 -> dmdt dc 70 3; dmdt sc 4 70       (stock cluster context redefined to show 3, not 33)
 -> videoencoderservice encodes that window -> MOST150 -> cluster
 -> release: dmdt dc 70 33           (stock map back)
```

**[mcm]** (`docs/CarPlay.md`, `docs/Development.md`, `scripts/enable_hook.sh`)

- The window is sized to the stock cluster map window **33**, read from `dmdt gd` at install (`$1 == 33`, the `W x H` fields). A wrong size arrives as stripes. Per-train fallbacks and a card override (`GAL_PLAYER_WINDOW`) exist because some units list no window 33 until the cluster has shown the stock map.
- Context per car: 70 on VW, 72 on the A4 B9 / Q5 VC, 73 on the A6/A7 C7.5 Top-Kombi (window 800×298).
- The iPhone is asked for exactly that window size (`ALTSCREEN111_WIDTH/HEIGHT`); the physical millimetres set the phone's UI density.
- **`dmdt` loses its output when stdout is a file or pipe**: it ends with `_exit()` without flushing stdio, so the block buffer is dropped. They preload a two-line shim (`dmdt_flush.c`: `_exit` → `fflush(stdout); fflush(stderr); _Exit`) for every captured `dmdt` call.
- Their FAQ sends `MHI2Q_` units elsewhere; none of their binaries apply here.

## 🔧 What our tree already shares with it

The pipeline is the same up to the encoder: our hook receives stream 111, `altscreen_render` decodes it with OMX into displayable 99, Java switches the cluster to ctx 80/81, and on a MOST cluster `videoencoderservice` would capture the context. **[code]** (`docs/altscreen-and-video/CLUSTER_VIDEO_ENCODER.md`, `java_patch/com/luka/carplay/core/AltScreenModule.java`)

## ⚠️ What breaks on MOST (from code, not seen on a car)

| # | Problem | Where |
|---|---|---|
| 1 | The MOST encoder captures only the **first** displayable of a context (`preContextSwitchHook` → `setActiveDisplayable(display, firstDisplayable)`). Our ctx 80 is `{98, 101, 102, 99}`: the cluster would get plane 98 (maneuver overlay), not the map. | `java_patch/de/audi/tghu/fwhmi/DisplayManagerMIB2High.java:190-196` |
| 2 | 101/102 (KDK backings) are created only when `sysConst(541) == 2` (FPK). On MOST, ctx 80/82 reference displayables nobody created. | `DisplayManagerMIB2High.java:249` |
| 3 | Stock MOST frame rate is **10 fps** (`FPS_FULL = 10`, reduced 1, off 0). We set 30 on MOST. | `java_patch/de/esolutions/hmi/widgets/audi/evo/high/widgets/CombiMapController.java:68`, `AltScreenModule.java:49` |
| 4 | Stock `CombiMapController.updateFrameRate()` calls `setUpdateRate` on every model update. Our DM blocks stock `switchContext` while CarPlay owns terminal 1, but not `setUpdateRate`: stock could drop the rate to 1 or 0 under the CarPlay map. | `CombiMapController.java:339-353` |
| 5 | Release restores ctx 74 `{20, 102, 101, 33}`. On MOST the encoder would capture 20 (KDK), which has content only during native guidance. | `AltScreenModule.java:45`, `:710-724` |
| 6 | The hook advertised a fixed 1440×542 display (292×110 mm) with three VC-specific view areas and safe frames. **Fixed in step 4.** | `common/cluster_geometry.h`, `hook/altscreen/altscreen_hook.c` `build_cluster_dict` |
| 7 | The PRISM loader is laid out on a 1440×542 canvas (it is scaled into the window, so it is only distorted, not broken). | `altscreen_render/loader/loader_layout.h`, `loader/prism.h:8` |
| 8 | Our cluster dump writes `dmdt gs/gd/gc` to files: if our `dmdt` behaves like the Harman one, those files come back empty. | `clusterdump_MoreIncredibleBash/mod/custom.sh` |
| 9 | `altscreen_render` (Vdec2) and a running MOST encoder (Venc) share the Qualcomm videoCore; the FPK comment in `AltScreenModule` records a `VCD_HWTimeoutHandler` deadlock when the encoder loops while Vdec2 opens. | `AltScreenModule.java:77-82` |

Already fine: `altscreen_render` takes its size from `ALTSCREEN_W/H` (`altscreen_render/sink_omx_qnx.c:1506-1517`); `ClusterLayerController.reapply()` is a no-op without a stock FPK layout.

## 🛠️ Plan

1. **Java contexts.** In `DisplayManagerMIB2High.defineContexts`, on non-G24 with `sysConst(541) != 2`: `dc[80] = dc[81] = {99}`, `dc[82] = {33}`. In `AltScreenModule` (key on the existing `useMostEncoderRate`): nav active maps to 81 (no 80), "Maps on Cluster off" never uses 82.
2. **Stock context and rate on release.** `DisplayManagerMIB2High.switchContext` reports every terminal-1 request from a non-writer thread (`AltScreenModule.noteStockClusterContext`). Override `setUpdateRate(int, int)`: while CarPlay owns terminal 1 on MOST, drop stock writes and remember the last value. Release on MOST: `setUpdateRate(1, 0)` → `switchContext(last stock ctx, fallback 72 = {33})` → `setUpdateRate(1, last stock rate, default 10)`. FPK behaviour stays exactly as it is.
3. **Rate.** MOST takeover uses 10 fps (stock full rate) for the first car test; raise only after watching the encoder's CPU time and the cluster. For car trials, `/mnt/persist/carplay/cluster_fps` holds one integer 1–30 (`echo 20 > /mnt/persist/carplay/cluster_fps`); it is read at every takeover, so it applies from the next CarPlay connection without a reboot, and logged at WARN in `/tmp/carplay_java.log` (`MOST cluster rate 20 fps from …`). Delete the file to return to 10; anything else in it is ignored with a WARN. Try 15, 20, 30 and compare `series/*_ves_times.txt`, `sloginfo` (videoCore/MOST errors) and the picture.
4. **Geometry from the environment (done).** `common/cluster_geometry.h`, header-only and shared by the hook (`build_cluster_dict`) and `altscreen_render` (`av_sink_open`), so both always agree: `ALTSCREEN_W/H` (even, 160–1920 × 96–1080), optional `ALTSCREEN_PHYS_W/H` (mm, 20–600; default derived from the VC pitch 292/1440 and 110/542 mm per px, so 800×298 gives 162×60 mm) and `ALTSCREEN_SAFE=x,y,w,h` (default the whole frame). Unset, malformed, odd or 1440×542 keeps the VC constants byte for byte; a custom window gives three identical view areas. The outcome is logged at WARN (`cluster geometry: …`). `carplay.env` maps `CLUSTER_KIND=most`, `CLUSTER_MAP_SIZE=WxH`, `CLUSTER_SAFE`, `CLUSTER_PHYS=WxH` onto those keys and exports nothing for `vc`. Tests: `tests/altscreen_cluster_geometry_test.c` (parser) and `tests/altscreen_command_night_test.c` (the /info dictionary), both in `scripts/altscreen_validation.py` (`geometry`, `command_night`).
5. **carplay.env + installer (done).** Template block `CLUSTER_KIND=vc|most`, `CLUSTER_MAP_SIZE=WxH`, `CLUSTER_SAFE=`, exporting `ALTSCREEN_W/H/SAFE` only for `most`. Installer `gate_cluster` (modelled on `gate_audio`): `most` when `dmdt gs` shows the cluster on terminal `MOST`, else by the coding byte `02`, else when `/mnt/app/eso/hmi/enableKombiMapMOST` exists (**[car]** the P4212 / MU1177 Top-Kombi unit shows the map but has no flag file); size from a card override, else `dmdt gd` window 33 (through the flush shim), else the previous value, else a loud warning. Keep the previous value across reinstalls like `PREV_AMP_MODE`. Implemented as `gate_cluster` / `cluster_detect` / `cluster_window_from_dm` / `cluster_size_norm` in `install_MoreIncredibleBash/mod/custom.sh` (card file `mod/cluster_map_size.txt`; `dmdt gd` with a 10 s limit and `$RES/libdmdt_flush.so` preloaded when shipped; sizes rounded down to even, 160–1920 × 96–1080), tested by `scripts/test_install_cluster_gate.sh`.
6. **`dmdt` flush shim (done).** Our own `libdmdt_flush.so` (same idea), built in `scripts/build_renderers.sh`'s Docker run, shipped in the install payload and in a new `build/clusterdump_<stamp>.zip`. The dump uses it when present and falls back to plain `dmdt`, noting in `info.txt` which one ran and whether the output was empty. Implemented: `tools/dmdt_flush/dmdt_flush.c` (`_exit` → flush stdout/stderr → `_Exit`, the one export, checked in the build), `scripts/build_renderers.sh` → `build/libdmdt_flush.so`, `scripts/prepare_install.sh` → `mod/carplay/libdmdt_flush.so` and `build/clusterdump_<stamp>.zip`; tests `scripts/test_dmdt_flush.sh` (Linux LD_PRELOAD, SKIP on macOS) and `scripts/test_clusterdump_mib.sh`. **[car]** First dump on an MHI2Q P4212 / MU1177 unit (stock, no mod): with the `_exit`-only shim preloaded, `dmdt gs`/`gd` exited 0 with empty files and `gc` was cut at 10240 bytes, mid-line, on a stdio block boundary. So the MHI2Q `dmdt` does lose its output, and its exit path is not caught by the `_exit` interposer. The shim now also makes stdout line-buffered in a constructor (output no longer depends on the exit path); **[car]** re-run on the same unit: `gs`, `gd` and `gc` all came back complete. **No screenshots:** the dump no longer calls `dmdt ts`. In all four runs on that unit `dmdt ts 0` saved its picture, `displaymanager` then took a SIGSEGV within about a second, as `dmdt ts 1` (the MOST display, listed as `size: 0 x 0`) started; later `dmdt` calls hung, the RCC began `SavePersistency` 5–7 s after the fault and the unit rebooted during the time series. Which of the two screenshots is at fault is not separated. Everything those four dumps recorded after the screenshots (`pidin_*`, `ves_*`, `sloginfo`, `series/`) describes a unit without a DisplayManager.
7. **Dump additions (done).** `libairplay.so` size + sha1 (hook fit on MU1177), `smartphone_integrator.json`, `qcdisplaycfg*.xml`, `pf*.conf` CarPlay lines, `/tmp/carplay_java.log` `cluster platform:` line and `carplay.env` when the mod is installed. Implemented in `clusterdump_MoreIncredibleBash/mod/custom.sh`: `airplay_lib.txt` / `airplay_cksum.txt` (live and `.carplay-stock`), `pf_carplay.txt`, `/proc/boot/qcdisplaycfg_MMX2.xml` and `smartphone_integrator.json` in `files/`; with the mod installed `carplay.env`, `cluster_fps` and `carplay_cluster_log.txt`, which keeps only the cluster lines (`cluster platform:`, `cluster geometry`, `cluster -> ctx`, MOST, drift, renderer open) of the Java, hook and renderer logs.
8. **Tests.** `AltScreenStartupTest` scenarios `most-81` (nav keeps 81, rate 10) and `most-release` (restores the last stock ctx and rate, falls back to 72); `test_clusterdump_mib.sh` for the shim/fallback; installer gate test; `scripts/test_java_transports.sh` scenario list.
9. **Docs.** Update [Cluster Contexts](CLUSTER_CONTEXTS.md), [Cluster Video Encoder](../altscreen-and-video/CLUSTER_VIDEO_ENCODER.md) and [Landmines](../LANDMINES.md) once the dumps confirm the stock contexts and window size.

## ❓ What the dumps must answer

- `info.txt`: MOST, as expected.
- `dmdt_gd.txt`: window 33 exists and its size; whether 101/102 are absent.
- `dmdt_gs.txt` / `dmdt_gc.txt`: which context the stock map uses on terminal 1 and its first displayable, with and without a route.
- `series/*_ves_times.txt`: the encoder is busy while the map shows (stock rate).
- Firmware files: whether MU1177's `libairplay.so` is the 210.81 build the hook expects. If not, update the unit to `P5092`/`P5152` (MU1329) before any install.

## 🧰 Build notes

The QNX parts need the `qnx65-armv7-toolchain` Docker image and the Java parts need JDK 8 (`scripts/java_env.sh`). The build scripts bind-mount the checkout (`-v "$PROJECT_DIR":/src`), so a remote Docker daemon (`DOCKER_HOST=ssh://…`) sees its own disk, not this checkout: build on the machine that holds both the image and the clone.
