# MU1177 delta for the Java patch

MHI2Q_ER_AUG22_P4212 (MU1177) is an older European train. Of the stock HMI classes that `java_patch/` replaces, all match the Chinese MU1003 stock except the two below, so the build applies `java_patch_cn/*.patch` first and these on top. Each `.patch` carries only the stock difference, none of our own changes:

| Patch | MU1177 stock difference from CN MU1003 |
|---|---|
| `ExternalEventsListener.patch` | no `closeAllDrawer()` when the CarPlay screen is activated |
| `HighPriorityResourceTracker.patch` | no lock-screen refresh when the active device changes, no CarLife lock-screen constants |

`TMDeviceControl` and `NewDeviceHMIHandler` also differ (no CarLife "other mode" button), but those are stock bytecode with narrow inserts from `tools/java/TransportDevicePatch.java`, which pins their hashes.

`scripts/build_java.sh` compiles against `java_stock/EU_MU1177_lsd.jar` into `build/carplay_hook_mu1177.jar`; `scripts/audit_java_variants.sh` requires 0 linkage errors. The installer selects this jar only for the exact train `MHI2Q_ER_AUG22_P4212`. It has been checked offline only, not on a car, so the train is not in the installer's verified list.

When a patch stops applying, regenerate it as described in `java_patch_cn/README.md`, starting from the file with the CN patch already applied.
