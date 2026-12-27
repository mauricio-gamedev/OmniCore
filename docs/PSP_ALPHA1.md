# OmniCore Alpha 10 — navigation, full-page settings and AMOLED theme

## Status

Alpha 1 (PPSSPP v1.20.4) corrected PSP image presentation with an OmniCore-owned off-screen framebuffer and centered, aspect-preserving presentation, passed CI (head `0f94055`, run 51537881753) and was validated on physical hardware. Alpha 2 is the Phase 1 core update: the pinned PPSSPP libretro core moves from v1.20.4 to the upstream **v2.0.2** stable release, with no menu, control or optimization changes. Every commit on this branch needs its own CI run and physical-device testing before the update is considered verified.

Adaptations required by 2.0.2: the upstream libretro options `ppsspp_lazy_texture_caching` and `ppsspp_gpu_hardware_transform` were removed, so the host no longer sets them; the upstream `b.sh` dropped the `--no-sdl2` flag, so the workflow no longer passes it. All other host core options (`backend=opengl`, `cpu_core=JIT`, internal resolution, frame skipping disabled, crop-to-16:9 disabled, buffer-effect/GPU-readback skips disabled) exist unchanged in 2.0.2.

**Not included:** the standalone PPSSPP 2.0 firmware/XMB features. OmniCore bundles no PSP firmware, ROMs or BIOS, and the host still requests the OpenGL ES libretro context — **Vulkan is not implemented or claimed**. Save states created with the 1.20.4 core may not load on 2.0.2; test with a backup and do not overwrite the only copy.

## Phase 3 (Alpha 5): PSP configuration, perf meter, host optimization

Optimization lives in the OmniCore host, not in a PPSSPP fork; the core is only configured through its real libretro options (verified against `libretro/libretro_core_options.h` at tag v2.0.2; Vulkan-only MSAA and options removed upstream are never offered, and frame skip stays forced off).

- **Configuration system** in the same shape as the other cores (menu ⋮ → Configurações do PSP): presets Desempenho / Equilibrado / Qualidade / Personalizado. Real options: internal resolution (auto/1×/2×), texture filtering, anisotropic filtering, smart 2D filtering, lower resolution for effects, skip buffer effects, skip GPU readbacks, fast memory, I/O timing, full-ISO RAM cache, buffered graphics commands, frame duplication to 60 Hz and low-latency CPU timing. Texture/anisotropic/effects/skip/duplication/latency options apply **live** (the host now reports `GET_VARIABLE_UPDATE` once after a change and PPSSPP re-reads its options in `retro_run`); resolution, ISO cache, fast memory, I/O timing and buffered commands apply on the next game start and the UI says so. A manually chosen pre-Phase-3 resolution migrates to a Custom config. Audit find: the PPSSPP default anisotropic filtering is **16×**; Equilibrado uses 2× and Desempenho turns it off.
- **Perf meter** (menu toggle, persisted): real presented FPS, average/worst frame work time (retro_run + present + swap), late frames and audio underrun/dropped counts, from relaxed atomic counters with no allocation or locking in the frame path. No frame skip, no inflated numbers.
- **Host optimizations**: the presenter clears only the letterbox bars (scissored) instead of clearing the whole surface and drawing the game quad over it; audio ring copies are chunked `memcpy` spans instead of per-frame loops in the AAudio callback, with a drift bound that skips stale audio instead of accumulating up to ~0.7s of latency; touch input is deduplicated before crossing JNI (quantized analog, changed buttons only); core debug logs are dropped instead of formatted into logcat. Savestates and the Alpha 4 controls are untouched.
- No FPS gain is claimed from code alone; the perf meter exists so before/after is measured on device.

## Phase 2.1 (Alpha 4): touch comfort redesign

Device testing of Alpha 3 confirmed savestates/save-load work well, but the touch controls were still uncomfortable. Audit found the cause: control sizes were fractions of the short screen side, making face buttons ~44dp across with overlapping enlarged touch targets (adjacent centers ~74dp), L/R ~37dp glued to the top corners, and a fixed analog stick the thumb loses when it drifts. Alpha 4 fixes the cause:

- **Floating analog stick** (default; fixed stick remains a setting): spawns where the thumb lands in the left zone (left 44% of the screen, below 58% height, clear of the D-pad), its center follows the thumb past the rim (dynamic recentering, input never drops), gentle response curve (fine at small deflections, full at the rim), small deadzone. The saved layout position is the stick's anchor/ghost and is what the editor drags; size/opacity/hide still apply.
- **Buttons sized in dp** inside the natural thumb arcs, away from system-gesture edges: face buttons 62dp across with ~88dp between adjacent centers (touch targets no longer overlap), D-pad 54dp, L/R 60dp wide pills pulled in from the corners, analog base 108dp. Touch target is 1.30× the drawn size; pressed feedback is immediate (scale + highlight + short optional vibration).
- **Multitouch**: per-pointer tracking, slide between buttons with hysteresis (no flicker between neighbors), sliding off every button releases it while keeping the finger tracked for slide-in, releasing one finger never drops another, allocation-free hit testing on the touch path, and system-gesture exclusion rects over the controls and analog zone so Android edge gestures do not steal touches.
- All Phase 2 customization is preserved (edit mode, per-control size/opacity/visibility, presets, restore, cancel, deadzone/sensitivity/vibration, persisted layout). Users with a saved custom layout keep their positions; applying the "padrão" preset adopts the new default positions.

## Phase 2 (Alpha 3): savestates and touch controls

- **Savestates**: the PSP host now loads `retro_serialize_size`/`retro_serialize`/`retro_unserialize` from the PPSSPP libretro core and executes save/load requests on the emulation thread between frames (also while paused), never concurrently with `retro_run`. Five slots per game (keyed by the stable library game id) live under the PSP `states` directory; the in-game menu lists each slot with date/time and size, confirms before overwriting, and reports core refusals (incompatible/corrupt state) instead of failing silently. Writes are atomic: a sibling `.tmp` file is flushed/fsynced and renamed over the slot, so a crash mid-write cannot corrupt the previous state.
- **In-game (Memory Stick) saves**: the core receives the app-private PSP `saves` directory via `RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY`; the directory is created during storage preparation and persists across sessions in internal storage. Alpha 3 also fixes the bundled-assets marker (it still said v1.20.4), so PPSSPP 2.0.2 assets now actually replace the old ones on upgrade instead of being skipped.
- **Touch controls**: clean translucent rendering with smart opacity; ergonomic default layout; touch targets larger than the drawn circles with nearest-control hit testing; per-pointer multitouch with slide-between-buttons; an edit mode (menu ⋮ → Editar layout) to drag every control (including the analog stick), resize and set opacity per control, hide/show individual controls, apply presets (padrão/compacto/grande) or restore the default, with cancel restoring the pre-edit layout. Analog deadzone/sensitivity and vibration intensity are adjustable; the whole layout persists in PSP-only preferences and is reapplied on launch. The previous global size/opacity/smart preferences remain as defaults, so existing users keep their settings.
- **Unified menu**: pause, save/load state, graphics (internal resolution auto/1×/2× — only options the core really exposes through this host), touch configuration, layout editing, controls/status visibility, smart profile and exit. No Vulkan entry exists because there is no Vulkan backend.

## What changed in the corrective pass

- OmniCore creates a PSP-owned OpenGL ES framebuffer and texture instead of handing PPSSPP the default Android surface framebuffer.
- The presenter scales the rendered image to the largest rectangle that preserves the PSP 480×272 aspect ratio, centers it, and uses black letterboxing where needed. It does not stretch the image or crop PSP lines.
- The host supplies the framebuffer requested by the PPSSPP hardware-render callback and attaches depth storage when requested, with an explicit error if the requested depth/stencil layout cannot be supported.
- A lightweight presentation shader runs in the same PSP-owned process. It does not read frames back to the CPU.
- The initial smart profile uses 1× internal rendering on devices with limited memory or severe thermal pressure. 2× internal resolution is selected only for devices with at least 8 GiB total RAM, at least 3 GiB currently available, no low-RAM classification, and thermal status below severe.
- The smart profile is selected before launch and can be inspected from the in-game menu. It does not dynamically rewrite renderer options during gameplay.
- JIT/OpenGL ES hardware rendering remain the requested baseline; fixed and automatic frame skipping stay disabled. Crop-to-16:9 and visual/performance hacks that can remove effects are explicitly disabled.
- The presenter restores the GL state it touches (depth/stencil/blend/cull/scissor enables, color mask, clear color, program, texture and buffer bindings) before returning control to the core, so PPSSPP's cached state cannot desync between frames. Depth storage prefers 24-bit (`GL_OES_depth24`) with a 16-bit fallback when the driver rejects it.
- Graphics menu: automatic / 1× / 2× internal resolution, persisted in PSP-only preferences and applied at the next game launch. Touch controls: persisted size and opacity, plus intelligent opacity that dims idle controls (including the analog stick and labels) and brightens them around active input.
- **Vulkan is not implemented.** The PSP host requests the libretro OpenGL ES hardware context; there is no Vulkan backend or menu entry, and none should be claimed until a real Vulkan path builds and is tested on device.

## Isolation contract

- PSP uses Android process `:psp` and loads only `omnicore_psp_runtime`; PPSSPP is dynamically loaded inside that process.
- This work is restricted to PSP-owned runtime files and PSP launch integration.
- Existing PS1, N64 and PS2 core/runtime source paths and touch overlays remain protected by the build workflow's baseline guard. Do not refactor these systems as part of the PSP work.

## Pinned upstream

- Project: https://github.com/hrydgard/ppsspp
- Tag: `v2.0.2`
- Commit: `facf1f401c5fe1cf56c66463352c80ec1f2f7419`
- Frontend: PPSSPP libretro port for Android ARM64 and ARMv7
- Renderer: OpenGL ES hardware context through the dedicated EGL surface

## Import and game files

Supported formats are ISO, CSO and PBP.

- **Automatic mode** recognizes PSP ISO and CSO images by content, never by filename alone: the ISO9660 primary volume descriptor and root directory must contain the PSP markers (`PSP_GAME` directory and/or `UMD_DATA.BIN`). For CSO (CISO v1), only the blocks holding the volume descriptor and root directory are decompressed, with bounded reads; layouts the probe cannot validate safely (other CSO versions, sub-sector blocks, implausible sizes) are not guessed. Automatic folder import also content-checks ISO/CSO files nested in subfolders for PSP only, leaving PS1/N64/PS2 folder semantics unchanged.
- **PBP stays explicit-only**: the `\0PBP` container is also used by PS1 classics and has no bounded proof that separates the two, so PBP requires **Import as → PSP**.
- **Import as → PSP** remains available for every supported format and enables the bounded recursive folder scan for PSP libraries.

Game images remain user-supplied. The app does not bundle games or proprietary firmware; original game files are not overwritten.

## Controls

| Control | PPSSPP libretro ID |
|---|---:|
| Cross | 0 |
| Square | 1 |
| Select | 2 |
| Start | 3 |
| D-pad Up / Down / Left / Right | 4 / 5 / 6 / 7 |
| Circle | 8 |
| Triangle | 9 |
| L / R | 10 / 11 |
| Left analog | X / Y |

## CI and physical-device gates

The PSP-only workflow is generic: it triggers on any `agent/**` branch, reads the PPSSPP tag/commit from `config/ppsspp-pin.txt` and the app version from `app/build.gradle.kts`, builds the pinned PPSSPP core for ARM64 and ARMv7, builds/signs the APK, validates retained PS1/N64 libraries, checks the development signer and 16 KB alignment, and uploads the test artifact (`OmniCore-PSP-test-APK`, 14-day retention). The candidate is not considered complete until CI passes for the current head **and** the physical-device checks below are done. This branch is stacked on the Alpha 1 branch; PR #1 stays draft until its own disposition is decided.

Physical-device checks still required for Alpha 2: install over Alpha 1 and confirm library/saves are preserved, a game that worked on Alpha 1 still boots, visible game image fills the intended viewport without distortion, 3D depth remains correct in scenes such as God of War, touch and physical input work, audio stays continuous, pause/resume/relaunch do not leave a black surface, automatic and explicit PSP import still work, an Alpha 1 save state loads or fails gracefully (test without deleting the original), and auto/1×/2× resolution still applies. Performance gains must be measured on-device; no FPS increase is claimed from code inspection alone.


## Phase 3.1 (Alpha 6): CWCheat + audit

- PPSSPP-style cheat system: the real disc id is read from the image
  (UMD_DATA.BIN for ISO/CSO, PARAM.SFO DISC_ID for PBP; manual entry as a
  conscious fallback), the user imports their own `cheat.db` (CWCheat
  format, never bundled), only the exact disc-id section is extracted,
  and the per-game list is stored as a PPSSPP-compatible `<DISCID>.ini`.
  Re-import preserves on/off choices and manual cheats without
  duplicating. Cheats apply through the core's real libretro API
  (`retro_cheat_reset`/`retro_cheat_set` with `ppsspp_cheats=enabled`)
  on the emulation thread between frames, and are reapplied on game
  start. Manual CWCheat entry and per-cheat removal are in the menu.
- Audit fixes: core-option value pointer no longer dangles across
  threads; savestate/cheat requests use shared ownership so a timeout
  cannot leave a dangling request; letterbox clear rounds up so no 1px
  stale strip remains; CSO blocks that inflate short are rejected
  instead of zero-padded; PPSSPP asset install only writes its
  completion marker when every file actually copied.
- Known limits: cheat codes are region-specific (exact disc id match),
  `_M` master lines are skipped, and a cheat that writes bad memory can
  still crash the game exactly as in PPSSPP. No Vulkan, no frame skip,
  no ROM/BIOS/firmware, no bundled cheat database.

## Alpha 7: session lifecycle fixes (device feedback on Alpha 6)

Alpha 6 cheats worked on device, but importing `cheat.db` restarted the
game, frame time spiked to 16-20ms with occasional FPS drops (Alpha 5
was 59-61 FPS, zero drops, ~2.1ms max), and re-entering a game
sometimes never loaded until the app was killed. Root causes and fixes:

- `surfaceDestroyed()` stopped the core, so opening the file picker
  (which destroys the Android surface) killed the session and returning
  reloaded the game from scratch, recompiling shaders (the frame-time
  spike and drops). Now the surface only detaches: the EGL window
  surface is swapped for a 1x1 pbuffer on the emulation thread, the
  EGL context, core and game state survive, and returning reattaches a
  new window surface to the same session and presents the last frame.
  No context reset, no reload; cheats apply live while paused/detached.
  A lost EGL swap likewise detaches and waits for reattach instead of
  ending the session.
- Exit/re-enter raced the native singleton: a previous Activity's async
  `stop()` could join the emulation thread while a new Activity's
  `start()` assigned it. Start/stop are now serialized on a lifecycle
  lock, every session carries a generation, and stale stop/pause/
  savestate/cheat/option calls from a previous Activity are ignored
  instead of killing or disturbing the newer session. Native state
  (options, pending requests, input, perf counters, hw-render callback)
  is reset between sessions.
- Perf meter hygiene: counters reset on start/attach/resume, the first
  frame after start/attach/resume cannot become the worst frame or a
  phantom drop, and audio silence while paused/detached is not counted
  as underrun. The cheat engine stays enabled (toggling
  `ppsspp_cheats` live is not a proven PPSSPP libretro path); with no
  enabled cheats it only walks an empty/disabled list per frame.
- Start/preparation failures and a core that ends on its own now show a
  visible error with tap-to-retry instead of a silent black screen.

## Alpha 8: black-screen fixes (device feedback on Alpha 7)

Alpha 7 stopped the cheat.db import restart but returning from the
picker (and exit/re-enter) left a black screen. Root cause of the
import case, confirmed in code: detach destroyed the current 1x1 EGL
pbuffer and nulled `eglConfig_`, so every reattach failed with
EGL_BAD_CONFIG. Alpha 8 keeps the pbuffer and config alive while
detached (pbuffer dies after a successful attach or in teardown),
resets all EGL handles in `destroyEgl()` with `eglReleaseThread()`,
logs lifecycle events, and surfaces attach errors with tap-to-retry.
For exit/re-enter, a real exit now ends the `:psp` process after the
ordered stop, so the next game always starts in a clean process
instead of reinitialising PPSSPP over stale in-process state.


## Alpha 9: settings and cheats outside the game

Device feedback on Alpha 8 confirmed the black-screen fixes. Alpha 9
moves every PSP configuration out of the in-game menu into the
emulator UI, matching PS1/PS2/N64:

- New Compose `PSPSettingsDialog` (same shape as the N64/PS2 dialogs),
  opened from the PSP card in Systems and a new PSP card in Settings:
  gfx preset, full graphics/performance options, touch controls
  (opacity/size/deadzone/sensitivity/vibration/smart opacity/floating
  analog) and the perf meter. Same `PSPSettings` keys as before, so
  existing choices carry over; changes apply on the next game start.
  The smart profile is shown as information under the automatic
  resolution choice (it was only an info toast in-game before).
- Per-game CWCheat management from a **Cheats** button on PSP games
  in the library: import `cheat.db`, toggle, manual codes and removal,
  reusing `PSPCheats` and the same `psp/cheats/<DISCID>.ini` files.
  The disc id is read from the game content without starting a
  session (cached image first, typed id as fallback); toggles apply
  on the next game start, which the runtime already re-applies.
- The in-game menu is now session-only: pause/continue, save/load
  state, edit control layout (moves out in a later phase),
  show/hide controls, show/hide status, perf meter, exit.

## Alpha 10: navigation and theme

Device feedback on Alpha 9 confirmed settings/cheats outside the game.
Alpha 10 keeps that behavior and reorganizes the hub: Biblioteca,
Sistemas, Conquistas and Ajustes are separate destinations; every core
(PS1, N64, PS2, PSP) opens its settings as a full page with the same
section order (Preset, Gráficos, Sistema/Áudio, Controles touch,
Analógico, Extras) instead of a squeezed dialog; per-game PSP cheats
are also a full page. The theme is Material 3 Expressive on a
pure-black AMOLED base with one accent color per system. Saved
settings keys are unchanged, so existing choices carry over. Dead
pre-V4 UIs were removed. CI/device validation pending.
Dead pre-V4 UIs (`OmniCoreApp.kt`, `OmniCoreV3App.kt`) were removed in
the same change; the V4 hub is the only shell.
CI fix: shared-component accent argument on two settings rows.

## Alpha 11: Sistemas info-only + live touch preview

Device feedback on Alpha 10: Sistemas duplicated the Ajustes entries.
Alpha 11 makes Sistemas information/status only (core, state, library
count, technical detail; the stale "Play! PS2" name now reads
PCSX2 / ARMSX2) and keeps configuration solely under Ajustes. Every
core settings page gains a live 16:9 touch-controls preview hosting
the real in-game overlay: size/opacity/preset changes reflect
immediately, and "Editar posição" drags controls outside the game,
persisting through the same layout preferences used in game (PSP
`control_layout_v2`, PS2/N64 layout position/scale keys, PS1 global
control position/scale keys via a preview mode that never touches
per-game profiles). Page scroll locks while editing. No persistence
keys changed. CI/device validation pending.


## Alpha 12: fullscreen touch editor + cheat startup fix + stability

- Touch-controls editing opens a fullscreen landscape page (same size
  as the game) for PS1/N64/PS2/PSP, hosting each core's real overlay
  in edit mode with global opacity/size sliders and per-control
  actions; the settings preview is now read-only with an
  "Editar em tela cheia" entry. Same persisted layouts, no new keys.
- Cheats imported/toggled outside the game now apply: the saved list
  is published to `saves/PSP/Cheats/<DISCID>.ini` before the core
  boots (PPSSPP's own `__CheatStart` parses it), plus a delayed
  post-boot reapply through the libretro API. Previously the startup
  `retro_cheat_set` ran before the loader filled DISC_ID, so
  PPSSPP 2.0.2 wrote to a fake-ID file and nothing applied.
- Stability pass: presenter restores full vertex-attribute state;
  PSP PBP is no longer imported as PS1 in Auto mode; one corrupt
  library item no longer wipes the library; ROM cache hit requires
  exact length and atomic metadata; PSP overlay preview/editor no
  longer loads the native runtime in the main process; cheat saves
  are serialized with unique temp files and visible errors; NaN
  layout values are rejected; stale import texts corrected.

Note: N64/PS2 overlays stay scope-guard protected; the fullscreen editor recreates them on global slider changes instead of modifying them.
