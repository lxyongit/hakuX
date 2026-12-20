# RetroApp integration (app-dev)

The release application ID is `com.gzhuaiyun.haku_x`; Android component names and
extras retain `com.rfandango.haku_x`. Debug builds retain the `.debug` suffix.
RetroApp currently addresses the release package.

`LauncherActivity` accepts the protocol in RetroApp's
`android/app/src/main/kotlin/com/gzhuaiyun/retro/MainActivity.kt`:

- Game: a file/content data URI or `com.rfandango.haku_x.extra.GAME_PATH`
  (`rom_path` is also supported).
- Settings: `com.rfandango.haku_x.extra.ROUTE=settings`.
- Per-game settings: `ROUTE=game_settings`, game URI/path, optional `GAME_TITLE`
  and `GAME_RELATIVE_PATH` under the same extra prefix. Settings use the new
  core's title ID/version key; the relative path is the fallback, matching game launch.
- Driver import: `ROUTE=install_gpu`, with the granted ZIP content/file URI as data.

A desktop MAIN/LAUNCHER intent, or an intent with no route/game payload, exits
before storage authorization or initialization. This is entry routing, not caller
authentication: RetroApp's existing protocol does not supply a verified caller token.

Startup order is storage authorization, directory/HDD initialization, one-time
console region/language selection, optional driver work, then the requested screen
or game. Android 11+ uses all-files access; Android 9/10 use runtime storage
permissions (with legacy external storage on Android 10). Denial presents a retry.
Recreated activities serialize initialization through a shared startup mutex.

Shared paths come from `Environment.getExternalStorageDirectory()` for the current
Android user, under `rwEmulator/system/xbox` and `rwEmulator/roms/xbox`. An existing
native HDD is retained. A new installation uses an existing `hdd.img` or
`xbox_hdd.qcow2`, otherwise downloads `static/xbox/xbox.zip`, and imports the HDD
into staging before moving it into the core's private `files/native/hdd`. A shared
256-byte EEPROM is adopted with that import. The new HLE core does not require the
old MCPX/BIOS boot files. Existing native storage, saves and GPU library locations
remain compatible with the new core.

Console locale comes from Android's system configuration, not the app UI locale.
Xbox-supported languages map directly; unsupported languages use English. Asian
languages use region 2, US/CA/MX/BR use region 1, other locales use region 4
(country-less English uses region 1). Explicit existing console language settings
are retained. The completion flag is saved only after successful initialization;
later startups do not reset the language to the current phone locale. The core
accepts `region=1|2|4` alongside `lang=1..9`, with the title-based region default
retained for frontends that omit `region`.

Simplified Chinese system locales (Hans, or Chinese without a script outside
TW/HK/MO) select `https://mpgame.lxyong.com/api` and `https://cdn.lxyong.com`.
Other system locales select `https://retroapp.rwemulator.com/retroapp` and
`https://cdn.rwemulator.com`. Known CDN URLs from driver lists are remapped to the
selected CDN while retaining their path and query.

Optional driver discovery uses `/app/config?key=gpuItemsConfig` (Adreno) or
`gpuArmItemsConfig` (Mali). Model-specific entries are preferred; generic Turnip
entries are accepted only for Adreno, and ARM packages require a matching GPU
model. An active custom driver is retained. Only a successful automatic install
sets the success flag; failures remain retryable on a future startup. Invalid HTTP
responses, empty/truncated downloads, timeouts, unreadable/invalid ZIPs, missing
libraries, incompatible Android API requirements and unpack/switch failures all
show a notice and continue with the current driver. New driver libraries are
staged, with the old driver retained until replacement succeeds and restored on
switch failure. Optional downloads are time-bounded and temporary files removed.

No build, packaging, tests or checksum commands were run for this change. The new
native `region` option requires the updated native core in a future build.
