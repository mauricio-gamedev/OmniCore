# OmniCore PSP Alpha 2 — PPSSPP 2.0.2 device-test candidate

## Status

Alpha 1 (PPSSPP v1.20.4) corrected PSP image presentation with an OmniCore-owned off-screen framebuffer and centered, aspect-preserving presentation, passed CI (head `0f94055`, run 51537881753) and was validated on physical hardware. Alpha 2 is the Phase 1 core update: the pinned PPSSPP libretro core moves from v1.20.4 to the upstream **v2.0.2** stable release, with no menu, control or optimization changes. Every commit on this branch needs its own CI run and physical-device testing before the update is considered verified.

Adaptations required by 2.0.2: the upstream libretro options `ppsspp_lazy_texture_caching` and `ppsspp_gpu_hardware_transform` were removed, so the host no longer sets them; the upstream `b.sh` dropped the `--no-sdl2` flag, so the workflow no longer passes it. All other host core options (`backend=opengl`, `cpu_core=JIT`, internal resolution, frame skipping disabled, crop-to-16:9 disabled, buffer-effect/GPU-readback skips disabled) exist unchanged in 2.0.2.

**Not included:** the standalone PPSSPP 2.0 firmware/XMB features. OmniCore bundles no PSP firmware, ROMs or BIOS, and the host still requests the OpenGL ES libretro context — **Vulkan is not implemented or claimed**. Save states created with the 1.20.4 core may not load on 2.0.2; test with a backup and do not overwrite the only copy.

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
