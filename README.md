# OmniCore

> Android-first multi-system emulation hub focused on isolated console runtimes, stable frame delivery, precise touch input and device-aware performance.

[![Android](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Stable DEV](https://img.shields.io/badge/stable%20DEV-0.9.4-57D8FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.9.4-dev)
[![N64 Alpha](https://img.shields.io/badge/N64%20alpha-0.10.23%20Alpha%2024-9879FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24)
[![PS2 Alpha](https://img.shields.io/badge/PS2%20alpha-0.11.4%20Alpha%205-FF6A5F)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.4-ps2-alpha5)
[![PSP Preview](https://img.shields.io/badge/PSP-Alpha%203-PPSSPP%202.0.2-F6C85F)](https://github.com/mauricio-gamedev/OmniCore/pull/1)
[![Native](https://img.shields.io/badge/native-16%20KB%20ready-3DDC84)](app/src/main/cpp/)
[![Copyright](https://img.shields.io/badge/copyright-%C2%A9%202026%20%40mauricio--gamedev-6C63FF)](COPYRIGHT.md)

OmniCore is a **multi-system Android emulation hub**. Each console owns its runtime, settings, storage, input policy and performance logic while sharing one Android library experience.

<!-- OMNICORE_PUBLIC_STATUS_START -->
## Current status

| Channel | Version | Status |
|---|---:|---|
| Stable DEV | **0.9.4** | PS1 gameplay, video, audio and controls device validated |
| N64 maintenance | **0.10.23 Alpha 24** | Gameplay baseline protected; startup-only audio polish remains non-blocking |
| PS2 device-test | **0.11.4 Alpha 5** | Corrective build published and CI validated; physical-device retest in progress |
| PSP candidate | **0.12.0 Alpha 9 preview** | PPSSPP 2.0.2 core (Alpha 2, device-tested) plus Phase 2 savestate slots (device-validated) and Phase 2.1 comfort-redesigned touch controls (floating analog stick, dp-sized buttons in thumb arcs, hysteresis multitouch); Alpha 4 controls device-approved; Alpha 5 adds the PSP configuration system (presets + real PPSSPP core options, live-applied where the core supports it), a real-FPS perf meter and host optimizations (letterbox-only clear, chunked audio copies with drift bound, input dedupe); Alpha 5 device-tested (59-61 FPS stable, zero drops, ~2.1ms max frame in heavy scenes); Alpha 6 adds PPSSPP-style CWCheat support (user-imported cheat.db matched by real disc id, per-game cheat list, applied through the core retro_cheat_set API) plus a PSP audit pass (option-value race, savestate request lifetime, letterbox rounding, CSO partial-inflate and asset-copy completeness fixes); Alpha 6 cheats device-validated; Alpha 7 fixes the Alpha 6 lifecycle feedback (cheat.db import no longer restarts the game via surface detach/reattach, exit/re-enter session races serialized with generation guards, perf meter pause/import hygiene); Alpha 8 fixes the Alpha 7 black screens (detach no longer destroys the current EGL pbuffer/config so reattach after the cheat.db picker works; full EGL handle reset + eglReleaseThread; a real exit ends the :psp process after the ordered stop so re-entry always starts clean; attach errors are visible and retryable); Alpha 8 device-validated (cheat.db import and exit/re-enter fixed); Alpha 9 moves PSP settings and CWCheat management out of the game into the emulator UI (Compose PSP settings dialog from Systems/Settings like N64/PS2, per-game Cheats button in the library with disc-id detection without a session; in-game menu keeps pause, savestate, layout editing, meter and exit); Alpha 9 device-validated; Alpha 10 reorganizes navigation into separate destinations (Biblioteca, Sistemas, Conquistas, Ajustes), moves every core settings surface to a full page with the same section order, and applies a Material 3 Expressive AMOLED theme; Alpha 11 makes Sistemas information/status only (configuration lives solely under Ajustes, stale Play! PS2 name corrected to PCSX2 / ARMSX2) and adds a live 16:9 touch-controls preview with drag-to-position editing on every core settings page, reusing the same persisted layouts; Alpha 11 device-validated; Alpha 12 adds a fullscreen landscape touch-controls editor for every core, fixes cheats imported outside the game not applying (the list is now published to the PPSSPP-native per-game file before boot, since retro_cheat_set during startup writes to a fake disc id in PPSSPP 2.0.2), and a stability pass (presenter vertex-state restore, PSP PBP no longer imported as PS1 in Auto, library load tolerance, ROM cache length check, preview bridge isolation); Alpha 12 CI/device validation pending |

### Latest milestone — PS2 Alpha 5 corrective build

**OmniCore 0.11.4 PS2 Alpha 5** is the current PlayStation 2 device-test build. The latest corrective pass keeps the Alpha 5 version/tag while addressing physical-device feedback without moving to Alpha 6.

The PS2 track currently provides:

- isolated Android process: `com.omnicore.emulator:ps2`;
- pinned Play! backend revision `04bde0df87ee7c0e2f0151b51bb2cc22c88541da`;
- dedicated `PS2Backend` boundary between OmniCore and Play!;
- real Play! VM lifecycle, Android `Surface` rendering and content-URI disk boot;
- Play! `GameConfig.xml` compatibility database pinned and packaged;
- ARM64 + ARMv7 Play! builds with full LTO;
- real frame/draw-call telemetry JNI;
- Android frame-rate pacing and sustained-performance support where available;
- PS2 touch/controller layer, save-state UX and per-system settings isolation;
- user-owned PS2 BIOS picker/storage validation groundwork while the current Play! runtime still uses HLE BIOS;
- stable OmniCore DEV signer and native/APK 16 KB page-size compatibility validation.

### Alpha 5 corrective pass

The latest Alpha 5 rebuild specifically addresses three physical-device issues reported during testing:

- **renderer fallback black screen:** the previous measured tuning could persist an alternate Vulkan/GLES renderer after sustained low FPS and force it on the next launch. Automatic persistent renderer switching is now disabled, and stale per-game forced renderer state is cleared instead of being reused;
- **PS2 runtime stutter pressure:** memory/thermal telemetry remains available, but expensive device-pressure sampling is cached instead of being refreshed on every short sampler interval, reducing work on the gameplay path;
- **hub/UI scrolling stutter:** the always-running animated starfield behind the main Compose hub was replaced by a lightweight static starfield, reducing continuous drawing/overdraw while keeping the same visual identity.

This corrective build **does not lower the selected PS2 internal resolution, enable cycle skipping or trade away the 1.0× quality floor** to hide performance problems.

### SmartPerf policy for PS2

Optimization is part of the PS2 architecture, not a late-stage add-on. SmartPerf uses measured information only when the backend exposes it, and unknown timing fields remain unknown instead of being guessed.

Alpha 5 keeps the **1.0× minimum quality floor**, keeps cycle skipping disabled, and no longer changes the per-game renderer automatically on a later boot. Renderer changes remain explicit/user-controlled until a safer compatibility-aware policy is proven on hardware.

### PSP Alpha 4 candidate — savestates and comfort-redesigned touch controls

Alpha 4 (Phase 2.1) redesigns touch comfort after device feedback: floating analog stick with dynamic recentering and response curve (fixed stick optional), dp-sized buttons in the thumb arcs with non-overlapping touch targets, L/R pills pulled in from the corners, and hysteresis multitouch with system-gesture exclusion. Alpha 3 (Phase 2) added real PSP savestates (5 slots per game, atomic writes, executed on the emulation thread between frames via the core's libretro serialize API), a clean fully customizable touch layout (drag any control, per-control size/opacity/visibility, analog deadzone/sensitivity, vibration intensity, presets, persisted layout), and a unified in-game PSP menu (savestates, graphics, controls). It also fixes the bundled-assets marker so PPSSPP 2.0.2 assets actually replace the 1.20.4 ones on upgrade. No Vulkan is implemented or claimed; the host still uses OpenGL ES, and no firmware/ROM/BIOS is bundled.

### PSP Alpha 2 candidate — PPSSPP 2.0.2 core update

Alpha 1 (PPSSPP v1.20.4) fixed PSP image presentation — PSP-owned hardware framebuffer, centered aspect-preserving GLES presentation, no crop or stretch — and was validated on physical hardware. Alpha 2 keeps that host unchanged in behavior and updates only the pinned PPSSPP libretro core to the upstream **v2.0.2** stable release. The standalone PPSSPP 2.0 firmware/XMB features are **not** included: OmniCore bundles no PSP firmware, and the PSP host still uses the OpenGL ES libretro context (Vulkan is not implemented or claimed). Save states created with the 1.20.4 core may not load on 2.0.2; keep a backup before testing.

The launch profile is conservative: native 1× internal resolution on low-memory/thermally pressured devices, 2× only when total/available RAM and thermal state leave sufficient headroom. Frame skipping stays disabled, and quality-reducing options such as crop-to-16:9, skipped buffer effects and skipped GPU readbacks are disabled. Alpha 2 still requires its own CI run and physical-device validation; FPS gains are not claimed from the core update alone. PSP ISO/CSO games are also recognized in automatic library import by their ISO9660 `PSP_GAME`/`UMD_DATA.BIN` root markers (PBP remains an explicit Import-as-PSP choice, since the container is shared with PS1 classics). Vulkan is not implemented for PSP; the runtime uses OpenGL ES.

The PSP runtime remains isolated in process `:psp`. PS1, N64 and PS2 implementations are not being refactored. See [PSP corrective candidate notes](docs/PSP_ALPHA1.md) and [PR #1](https://github.com/mauricio-gamedev/OmniCore/pull/1).

### Downloads

**PS2 Alpha 5 release**
https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.4-ps2-alpha5

**Direct PS2 Alpha 5 APK**
https://github.com/mauricio-gamedev/OmniCore/releases/download/v0.11.4-ps2-alpha5/OmniCore-v0.11.4-ps2-alpha5-debug.apk

**N64 Alpha 24 release**
https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24

**Stable PS1 DEV**
https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.9.4-dev

### Latest validation

GitHub Actions run **32278321118** completed successfully for the corrected PS2 Alpha 5. It passed protected PS1/N64 rebuilds, Alpha 5 source contract validation, Android toolchains, stable DEV signing preparation, pinned Play! + GameConfig fetch, dual-ABI full-LTO build, telemetry JNI validation, signed APK assembly, signer verification, native/APK 16 KB compatibility, GPL source archival and prerelease publication.

Physical-device validation of the corrective build is **in progress**; runtime behavior is not marked solved until the new APK is retested on hardware.
<!-- OMNICORE_PUBLIC_STATUS_END -->

## Runtime isolation

- **PS1** remains on its validated PCSX-ReARMed path.
- **N64** runs in `com.omnicore.emulator:n64` and keeps the protected Alpha 24 gameplay baseline.
- **PS2** runs in `com.omnicore.emulator:ps2`, with its own backend, lifecycle and performance path.

PS2 CI rejects accidental changes to protected PS1/N64 runtime-owned source paths.

## Protected N64 baseline

The N64 maintenance channel preserves:

- Intelligent **1.5×** internal resolution: `960×720` at 4:3 / `960×540` widescreen;
- framebuffer emulation protected;
- Dynarec-first CPU path;
- HLE RSP default;
- PrecisionGovernor v2.1;
- CruiseGuard / MicroBurstShield / NonBlockingTelemetry;
- CadencePolish + DirectPresenter;
- AudioBackend Auto + AudioHealthWatch;
- StartupAudioGate + SmoothAudioResampler + SyncSlew + ElasticAudioBridge + TransitionAudioShield;
- Smart Analog / Kirby profile;
- RacingComfort v2 / Mario Kart 64 profile;
- editable touch-control positions and sizing;
- optional D-pad visibility;
- USB/Bluetooth controller input;
- save RAM and save states;
- StarUI Smooth;
- offline Achievements v2 / Constelação OmniCore.

## Multi-system roadmap

| System | Backend direction | Status |
|---|---|---|
| PlayStation 1 | PCSX-ReARMed / libretro | **Functional / device validated** |
| Nintendo 64 | Mupen64Plus-Next / libretro | **Alpha 24 / maintenance** |
| PlayStation 2 | Play! behind OmniCore `PS2Backend` | **0.11.4 Alpha 5 / active device testing** |
| PSP | PPSSPP v2.0.2 / libretro | **Alpha 2 candidate / CI and device validation pending** |
| Wii / GameCube | Dolphin | Planned |
| Nintendo Switch | Experimental backend evaluation | Long-term |

## Android / build baseline

- `compileSdk` / `targetSdk`: 36
- `minSdk`: 26
- OmniCore Android NDK: `28.2.13676358`
- Play! Android build NDK: `29.0.14206865`
- Native runtime: C++20
- ABIs: `arm64-v8a`, `armeabi-v7a`
- native ELF/APK **16 KB page-size compatibility** verified in CI
- stable DEV signing certificate verified in release CI

## Reproducible cores

PCSX-ReARMed pin: `da2cb8ecd17fd0932ab6d94774c0522beebce6e3`

Mupen64Plus-Next pin: `f275caf4b2bfa1e6d1c51636746ea793f3d80320`

Play! PS2 pin: `04bde0df87ee7c0e2f0151b51bb2cc22c88541da`

Corresponding source/license material is kept with applicable builds and repository notices.

## Content and firmware policy

OmniCore does **not** include ROMs, game images, BIOS files, firmware, console encryption keys or proprietary game assets. Users are responsible for supplying content and firmware they are legally entitled to use.

## Ownership, copyright and third-party licenses

**Copyright © 2026 [@mauricio-gamedev](https://github.com/mauricio-gamedev).** Original OmniCore project identity, documentation, branding and original project material are protected by copyright except where an applicable source/component license grants additional rights.

Public repository visibility does not place original OmniCore material in the public domain. See **[COPYRIGHT.md](COPYRIGHT.md)**.

Third-party components remain governed by their own licenses. PCSX-ReARMed, Mupen64Plus-Next, Play! and their dependencies retain the rights and obligations granted by their respective licenses. See **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.

## Immediate development priorities

1. Complete physical-device validation of the PSP framebuffer/presentation correction (CI green per commit); verify depth, aspect ratio, import, touch and the startup profile.
2. Complete physical-device retest of the corrected PS2 Alpha 5 build.
3. Verify repeated game launch after sustained slow-motion no longer produces a black screen.
4. Measure remaining PS2 stutter/slow-motion without lowering the requested internal resolution.
5. Verify hub tab/scroll fluidity after removing continuous background animation.
6. Keep PS1/N64 protected while applying only evidence-driven PS2 corrections.

---

**OmniCore — original project authorship and rights: [@mauricio-gamedev](https://github.com/mauricio-gamedev). Repository maintained at `mauricio-gamedev/OmniCore`.**
