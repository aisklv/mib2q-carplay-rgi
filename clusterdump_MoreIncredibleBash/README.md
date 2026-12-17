# Cluster dump (M.I.B.)

A read-only dump of how the head unit feeds the instrument cluster. It is meant for cars
**without a Virtual Cockpit** whose analog cluster still shows the stock navigation map
("Top-Kombi", map sent over MOST). The dumps help with ongoing work to adapt the
CarPlay cluster map to that screen. **That support is still in development and is not in
the installer yet.** The dump itself runs on any Audi MHI2Q.

It changes nothing on the unit: no file under `/mnt/app` or `/mnt/system`, no coding,
persistence or EEPROM write, no service started or stopped. `dmdt` is used only with
`gs`/`gd`/`gc` (print) and `ts` (screenshot to a temporary file in RAM, removed after
copying), never with `dc`/`sc`/`sb`/`dm`. Each command is stopped after 15 s.

## Run it

1. Take `clusterdump_<stamp>.zip` from a release (or `build/` after `make build`) and copy its
   `mod` to the root of your M.I.B. SD card (it replaces `mod/custom.sh` and `mod/command.sh`;
   copy the CarPlay installer again before installing the mod later). The zip adds
   `libdmdt_flush.so`: `dmdt` drops its report when the output goes to a file, and the shim
   keeps it. A plain copy of this folder from the repository works too, but `dmdt_*.txt` may
   then be empty (`info.txt` says so).
2. Park, ignition on. Start the stock navigation **without** a route and show the map on
   the cluster. Open the Green Engineering Menu → **m.i.b. → Advanced Settings → Run Custom
   Script** (**Run individual script** on M.I.B. V3.7.1 and older). Wait for `DONE`
   (about 1–2 min: the run ends with a short time series).
3. Start a route in the stock navigation, keep the map and the next maneuver on the
   cluster, run the script again.
4. Connect the iPhone by USB, open Apple Maps or Google Maps with a route, run the script again.
5. Send the `cluster_dump` folder from the card (`001`, `002`, ...). `sloginfo.txt` and
   `sloginfo_rcc.txt` may contain your phone's name: look through them before posting publicly.
   It also helps to run it once after installing the CarPlay mod (with CarPlay connected): the
   dump then records what the mod decided about the cluster.

## What is saved

| File | Content |
| --- | --- |
| `info.txt` | run number, unit clock, cluster map mode (FPK / MOST / none), whether the dmdt shim was used, and `EMPTY` for any dmdt report that came back empty |
| `dmdt_gs.txt`, `dmdt_gd.txt`, `dmdt_gc.txt` | displays and resolutions, displayables, contexts |
| `screen_0.png`, `screen_1.png`, `screen_4.png` | what the DisplayManager draws for the centre screen and the cluster |
| `cluster_coding.txt`, `hmi_ls.txt` | cluster coding and the map flag files |
| `videoovermost_gate.txt` | the persistence value `videoovermost.sh` checks before streaming |
| `e2p_train.txt`, `e2p_mu.txt` | firmware train and MU version (EEPROM, ASCII bytes) |
| `pidin_*.txt`, `ves_*.txt`, `mlb_ls.txt` | processes, video encoder, MOST channels |
| `sloginfo.txt`, `sloginfo_rcc.txt` | system log of the MMX and of the RCC (MOST stack) |
| `airplay_lib.txt`, `airplay_cksum.txt` | size and checksum of the CarPlay library (and its `.carplay-stock` backup): whether the mod's hook fits this firmware |
| `pf_carplay.txt` | the firewall's CarPlay lines |
| `carplay_cluster_log.txt` | only when the CarPlay mod is installed: its cluster decisions (platform path, geometry, contexts) from its logs; no other log line is copied |
| `nav_find.txt` | where `komoviewstyle.conf`, `mapprefs.xml`, graphics and cluster-coding files live |
| `files/` | version files, display (incl. `qcdisplaycfg_MMX2.xml`), video encoder, DIO, smartphone integrator and navigation cluster configs; with the mod installed also `carplay.env` and `cluster_fps` |
| `series/` | 4 samples 5 s apart: `dmdt gs`, video encoder CPU time, cluster screenshots |

---

# Дамп приборки (M.I.B.)

Скрипт только читает. Он сохраняет, как голова передаёт изображение на приборку, и нужен
для машин **без Virtual Cockpit**, у которых аналоговая приборка показывает карту штатной
навигации («Top-Kombi», карта идёт по MOST). Дампы нужны для доработки: вывод карты CarPlay
на такую приборку **ещё в разработке и в установщике пока нет**. На блоке ничего не меняется.

1. Возьмите `clusterdump_<stamp>.zip` из релиза (или из `build/` после `make build`) и скопируйте
   его папку `mod` в корень SD-карты с M.I.B. (`mod/custom.sh` и `mod/command.sh` заменятся;
   перед установкой мода скопируйте установщик заново). В архиве есть `libdmdt_flush.so`: без
   него `dmdt` теряет вывод в файл. Папку прямо из репозитория тоже можно взять, но тогда
   `dmdt_*.txt` могут оказаться пустыми (это будет отмечено в `info.txt`).
2. Машина стоит, зажигание включено. Запустите штатную навигацию **без** маршрута, выведите
   карту на приборку. Инженерное меню → **m.i.b. → Advanced Settings → Run Custom Script**
   (в M.I.B. V3.7.1 и старше — **Run individual script**). Дождитесь `DONE` (1–2 мин:
   в конце снимается короткая серия во времени).
3. Задайте маршрут в штатной навигации, чтобы на приборке были карта и следующий манёвр,
   запустите скрипт ещё раз.
4. Подключите iPhone по USB, откройте Apple Maps или Google Maps с маршрутом и запустите
   скрипт ещё раз.
5. Пришлите папку `cluster_dump` с карты (`001`, `002`, ...). В `sloginfo.txt` и
   `sloginfo_rcc.txt` может быть имя телефона — просмотрите их перед публичной отправкой.
   Полезно снять дамп ещё раз после установки мода (с подключённым CarPlay): тогда в нём будет
   видно, что мод решил про приборку.
