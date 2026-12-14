# DroidDeck DS (DroidDeck Dual Screen): handoff for its own chat

Written 2026-12-14, when the app work was split from the Map Haacks chats. The new chat should put this file in the
DroidDeck-DualScreen repo as `HANDOFF.md` (on `dual-screen-map`) and keep it up to date from then on, the way
`HANDOFF.md` in DQ8MR-Map-Haacks is kept.

## Who does what
- John (GitHub `cloudhaacker`) owns the fork, has the ideas, designs and tests on his Ayn Thor (Android 13, dual
  screen). He is not a coder: plain language, start each reply with one sentence saying what comes next.
- Claude writes all the code. The README and release notes say so plainly (John's ideas, designs and testing; Claude's
  code). Upstream DroidDeck does not accept AI-written code, so nothing from the fork goes upstream; John may tell the
  DroidDeck creator about the features so they can write their own versions.
- John calls the app "DroidDeck DS" or "DDDS".
- Working agreements: one change per APK unless John agrees to bundle small ones; every APK release updates the handoff,
  commits, pushes and says whether it needs a new mod DLL too. When telling John which APK to install, copy the commit
  hash from `gh run view <id> --json headSha` or `git log`, never from memory (wrong hashes were given before).
- John wants Claude to have push access to the repo in sessions; ask him if GitHub permission is needed.

## Repos and branches
- App: `cloudhaacker/DroidDeck-DualScreen`
  - `dual-screen-map`: the real branch. Head 7295fa6 (2026-12-06, "Live map: chest icons 44 dp"). Based on the
    merge of DroidDeck 0.7.1 (plus upstream main up to f180d98), done 2026-11-19.
  - `main`: plain upstream at f180d98 (GitHub's Sync fork only updates `main`). Never install its APK: it is package
    `com.droiddeck.launcher`, clashes with the official install and has none of the fork's features.
  - Old branches, kept for reference: `dual-screen-0.7.1` (the merge before it was fast-forwarded),
    `sync-upstream-2026-11-06`, `upstream-test` (plain upstream with only the fork's build fixes, used to tell
    upstream bugs from ours), `volume-test-sdk28` (target SDK 28 test, ruled out).
- Upstream: `Droid-Deck/DroidDeck`. Now has tags up to 0.8.0 (and 0.7.11). Not merged into the fork since 0.7.1.
  Upstream added major features since, including its own bottom-screen magnifier.
- Mod: `cloudhaacker/DQ8MR-Map-Haacks` (the DQ8MR mod, formerly DualScreenBridge, now Map Haacks; plus the Windows
  viewer and the MapCamera tool). Moved out of the app repo on 2026-11-30 (commit 96281b4). Its `HANDOFF.md` has the
  full history of both sides up to now; the app parts are summarised here.

## Build and install
- No Android SDK in the Claude workspace, so CI is the only compile check:
  `gh workflow run "Build APK" --ref dual-screen-map`, then the `droiddeck-apk` artifact (about 188 MB). Read compile
  errors with `gh run view <id> --log-failed | grep "e: "`.
- Only the "Compile APK and Android tests" job matters. The sign, packs and publish jobs need upstream secrets and
  always fail in the fork.
- Our builds: package `com.droiddeck.dualscreen`, signed with the repo's test key, so they install beside official
  DroidDeck and update each other.
- `app/build.gradle` puts the CI-built add-on packs (`build/packs/*.tar.zst`, proot etc.) into the APK, because the
  fork's packs differ from upstream's published ones and the download would 404. Also in the fork: authorship check
  skipped, a Debian image mirror.
- Unit tests: Robolectric jars come from Google's Maven Central mirror and are cached (Maven Central answered GitHub
  runners with 429). If a unit test run still fails on downloads, rerun: `gh run rerun <id> --failed`. The workflow
  lets unit tests fail without losing the APK.

## What the fork adds (all on `dual-screen-map`)
- Game map bottom-screen mode (`SecondScreenMode.GAME_MAP`): `session/MapBridge.kt` (bridge server, `MapFeed`),
  `ui/SessionMapView.kt` (drawing), `ui/SecondScreenPresentation.kt` (bottom window, bar with Area / World / Icons /
  Live buttons). Docs: `docs/dual-screen-map-bridge.md` (only describes the first three message types; out of date, see
  below). Test sender: `tools/mapbridge/send_test_frames.py`.
- Live map: the app draws the DQ8 field map, town and dungeon maps, place dots, hero arrow, star and chest icons itself
  from data the mod sends once (cached in the app's `filesDir/livemap/...`). Pan, pinch and double-tap work while the game
  is paused. Quarter-size tile copies stop flicker when zoomed out. Arrow 40 dp, star sized to match, chests 44 dp
  (style C, bare chest; badge style kept behind `MapFeed.chestBadge`).
- Idle screen: place name, or the mod name with "Made with MelonLoader" at boot; game backdrop picture behind it.
- Per-game "Bottom screen at start" (drawer, Games page, Game settings). General default is upstream's again; the game
  map is opt-in per game.
- Start page setting (open Library instead of Steam) and a Quit tile on the bottom-screen menu.
- Screen zoom (`SecondScreenMode.SCREEN_ZOOM`, `ui/ScreenZoomView.kt`): bottom screen mirrors and zooms part of the top
  screen, for any game (made for Dragon Quest III HD-2D's minimap). Pinch and drag, saved per game, sharp/smooth and
  30/60 fps per game. Tested and working. Upstream now has its own magnifier: decide at the upstream merge whether to
  keep ours, drop it, or keep only what upstream's lacks.
- Thor volume: the AYN ROM applies its "Bottom Screen" volume to any app with a window on the bottom display, so the
  volume keys did nothing to game audio. Fix: "Game volume follows the volume keys" (on by default on the Thor):
  `input/OwnVolumeKeys.kt` takes the volume keys in running sessions and keeps DroidDeck's own level;
  `DeviceControlsComponent` publishes the gain in `volume.state` (Linux always sees full volume, so Steam shows no
  overlay); the sink (`tools/aaudio-sink/android-volume.h`) and the DirectAudio relay
  (`tools/directaudio/volume-control.patch`) apply it; lowest steps lifted to a ramp from -30 dB. Volume panel
  `ui/GameVolumeView.kt` (right edge, 15 steps, DroidDeck badge, speaker waves, red when muted). Tested working.
  The bottom window is also unfocusable while showing the map or zoom (harmless leftover from an earlier attempt).

## The bridge between app and mod (the contract)
- The app listens on `127.0.0.1:47200` for the whole session (`BL_MAP_BRIDGE` is set in the guest; the mod does not need
  it and simply tries that address every 5 s, which is also how the Windows viewer works). One client at a time.
- Framing, both ways: big-endian u32 length (type byte + payload), u8 type, payload. Over 16 MiB closes the connection.
- Mod to app: 1 picture (PNG/JPEG), 2 title, 4 idle (place name UTF-8, empty = show the credit), 5 backdrop JPEG,
  6 live state ("field x y facing", "td name x y facing arrow|star", or "off"), 7 field tile (row byte, column byte,
  JPEG 1024x896), 8 cursor PNG, 9 places ("mapNo kind x y" lines), 10 seen places, 11 marks (kind byte + PNG: 0 town,
  1 dungeon, 2 star, 5/6 chest closed/opened, 7/8 badge closed/opened; 3/4 are old dots, never drawn), 12 town art
  ("name variant\n" + JPEG), 13 chests.
- App to mod (type 3 commands): `view:area`, `view:world`, `icons:0|1`, `zoom:<f>`, `pan:<dx>,<dy>`, `view:reset`,
  `live:on`, `live:off`, `live:need:<indices>[;cursor][;places][;marks]`, `live:td:<name>`, `live:have:name=WxH,...`.
- The mod side of this lives in DQ8MR-Map-Haacks: `BridgeClient.cs`, `LiveMap.cs`, `LiveMapTowns.cs`,
  `LiveMapChests.cs`, `LiveMapCache.cs`, `HeadlessMap.cs`, `Backdrop.cs`, `ChestArt.cs`. The exact payloads are defined
  there; read them before changing the app's side. The Windows viewer (`viewer/` in that repo) mirrors the app's live
  map drawing: a drawing change in the app should be mirrored there (or noted for the Map Haacks chat).
- First job for the new chat: rewrite `docs/dual-screen-map-bridge.md` from the two sides' code so the contract is in
  one place, then keep it as the reference both chats follow.

## Thor setup notes (from testing)
- MelonLoader needs `WINEDLLOVERRIDES=version=n,b` in Game environment, profile "All Proton games". A per-game
  `WINEDLLOVERRIDES` replaces the merged value and drops the .NET and Media Foundation overrides.
- DQ8MR runs well with default GPU drivers, CachyOS Proton, the game at 30 fps, screen at 60 fps, no frame generation.
- Steam client: ARM64 is the general setting. x86-64 (FEX) felt smoother for DQ8MR but broke on 2026-11-19 after a Valve
  beta update. Wish: a per-game Steam client choice (each client keeps its own installed games, so it means a per-game
  session start).
- As of 2026-12-05 the Thor still ran an app from before Phase 1 (257be4f). Check that John has installed a build from
  7295fa6 or later before testing live-map things on the Thor.

## Open items for DroidDeck DS (John to set the order)
1. Merge upstream DroidDeck up to 0.8.x into a copy of `dual-screen-map` (as was done for 0.7.1: merge into a new branch,
   keep both sides in conflicts, CI build, John tests, then fast-forward). Decide about Screen zoom against upstream's
   magnifier. Re-check the Thor volume path after the merge (upstream touched audio before).
2. README: present the fork as "DroidDeck Dual Screen" in the original creator's writing style, list its features,
   say plainly that John designs and tests and Claude writes the code; DQ8MR only as what prompted the Game map mode
   (like DQ3 HD-2D for Screen zoom). John proofreads before it is pushed. A DDDS logo later.
3. Name: the idle screen and bridge docs still say "DualScreenBridge"; the mod is Map Haacks now. Accept both names.
4. Per-game Steam client choice.
5. Later, tied to Map Haacks: a bottom-screen map built from the fly-away's 3D view of each place (John's idea), live map
   speed (maps almost instant, no settle pause), modular bottom-screen panels (item menu, party status, battle menus).

## Working with the Map Haacks chats
- Map Haacks owns the DLL, the Windows viewer and MapCamera; DroidDeck DS owns the APK. The bridge above is the only
  link.
- Map Haacks is now mainly a Windows-first in-game map (map key N or Select, fly-away camera, town/World zoom, chests,
  version 0.11.2 on 2026-12-14). Its bridge and live-map code has been left as it was in the 0.7.x releases.
- Any protocol change goes into both handoffs, with which DLL and which APK go together. Older apps and DLLs should
  ignore message types and commands they do not know, as they do now.
- John moves information between the chats; each chat should say at the end of a release what the other side needs.
