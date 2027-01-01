# Firmware file dump (M.I.B.)

Copies the stock software the CarPlay mod depends on from a running MHI2Q unit to the SD card: the HMI (`/ifs/lsd.jxe`), its jars and bundles, the CarPlay, Bluetooth, Wi-Fi and display binaries, and the system configuration. Use it for a firmware train without an update archive, to check the mod against it on a computer. The unit is only read. The result cannot be flashed back.

1. Copy this folder's `mod` onto an M.I.B. SD card, replacing `mod/custom.sh` and `mod/command.sh`. The card needs a few GB free.
2. Park with the ignition on and, best, a charger connected. The copy can take 10–30 minutes.
3. Green Engineering Menu → **m.i.b. → Advanced Settings → Run Custom Script** (**Run individual script** on V3.7.1 and older).
4. Stay on that screen until it says **ALL DONE**. If it was interrupted, run it again: it continues where it stopped.

Everything is in `firmware_dump/` on the card. `DONE.txt` exists only after a complete run and names missing main files; `manifest.txt` holds the `cksum` of every source file. A card that already holds a dump of other software (another car, a firmware update, the mod installed since) gets a new folder, `firmware_dump_2` and so on; `unit.txt` tells them apart. Skipped, by file name, and listed in `skipped.txt`: password files, private keys and certificates (`*.key`, `*.pem`, `*.p12`, `*.pfx`, `*.pk8`, `*.psk`, SSH keys), Wi-Fi configs (`wpa_supplicant*.conf`, `hostapd*.conf`), pictures, fonts and logs. A secret under another name would still be copied. These are the manufacturer's files: keep them for your own analysis and do not publish them.

Test: `sh scripts/test_firmwaredump_mib.sh`.
