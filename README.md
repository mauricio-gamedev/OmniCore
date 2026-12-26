# OmniCore

> Hub de emulação multi-sistema para Android, com runtimes isolados por console, entrega de frames estável, controles touch precisos e desempenho adaptado ao aparelho.

[![Android](https://img.shields.io/badge/plataforma-Android-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![PS1](https://img.shields.io/badge/PS1-0.9.4%20DEV%20validado-57D8FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.9.4-dev)
[![N64](https://img.shields.io/badge/N64-0.10.23%20Alpha%2024-9879FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24)
[![PS2](https://img.shields.io/badge/PS2-0.11.5%20Alpha%206-FF6A5F)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.5-ps2-alpha6)
[![PSP](https://img.shields.io/badge/PSP-Alpha%209%20em%20desenvolvimento-F6C85F)](https://github.com/mauricio-gamedev/OmniCore/pull/7)
[![Copyright](https://img.shields.io/badge/copyright-%C2%A9%202026%20%40mauricio--gamedev-6C63FF)](COPYRIGHT.md)

O **OmniCore** reúne vários consoles em um único aplicativo Android. Cada sistema tem seu próprio runtime isolado, configurações, armazenamento, política de controles e lógica de desempenho, compartilhando uma única biblioteca de jogos.

> ⚠️ **Projeto em desenvolvimento ativo.** As builds publicadas são versões de teste (pré-lançamentos). Nada aqui é uma versão final estável, e cada sistema está em um estágio diferente de maturidade — veja o estado real de cada um abaixo.

<!-- OMNICORE_PUBLIC_STATUS_START -->
## Estado atual

| Sistema | Versão pública | Estado |
|---|---:|---|
| PlayStation 1 | **0.9.4 DEV** | Gameplay, vídeo, áudio e controles validados em aparelho |
| Nintendo 64 | **0.10.23 Alpha 24** | Linha de manutenção; base de gameplay protegida |
| PlayStation 2 | **0.11.5 Alpha 6** | Base PCSX2/ARMSX2 validada em CI; testes em aparelho em andamento |
| PSP | **Alpha 9 em desenvolvimento** | Preview pública antiga (Alpha 1) com problemas conhecidos; a linha nova está em PRs abertos, ainda não mergeada na `main` |

### PSP — desenvolvimento atual

A linha PSP foi reconstruída em branches/PRs empilhados ([#1](https://github.com/mauricio-gamedev/OmniCore/pull/1)–[#5](https://github.com/mauricio-gamedev/OmniCore/pull/5) e [#7](https://github.com/mauricio-gamedev/OmniCore/pull/7)), ainda **não mergeados na `main`** e sem release pública nova. O que essa linha já contém:

- Núcleo **PPSSPP 2.0.2** (libretro), substituindo o 1.20.4 da preview antiga;
- Importação de jogos por conteúdo (ISO/CSO; PBP e CSO v2 pela opção "Importar como PSP");
- Savestates com 5 slots por jogo;
- Controles touch reformulados e totalmente personalizáveis (analógico flutuante, editor de layout, presets);
- Configurações gráficas e de desempenho fora do jogo, no padrão dos outros sistemas, com presets Desempenho/Equilibrado/Qualidade;
- Medidor de desempenho (FPS real, tempo de frame, quedas);
- Cheats CWCheat com importação de `cheat.db` fora do jogo, por ID real do disco;
- Correções de estabilidade validadas em aparelho na Alpha 8 (importação sem reiniciar o jogo, sair/entrar sem tela preta).

A **Alpha 9** (configurações e cheats fora do jogo) está compilada e aguardando validação em aparelho. **Vulkan não está implementado** — o host PSP usa OpenGL ES, e nenhum backend Vulkan deve ser anunciado antes de existir e ser validado. Frame skip não é usado para inflar FPS.

A preview pública antiga continua disponível apenas como registro histórico, com problemas conhecidos de imagem e importação: [release AlphaExperimental](https://github.com/mauricio-gamedev/OmniCore/releases/tag/AlphaExperimental).
<!-- OMNICORE_PUBLIC_STATUS_END -->

## Sistemas

| Sistema | Backend | Estado |
|---|---|---|
| PlayStation 1 | PCSX-ReARMed / libretro | Funcional, validado em aparelho |
| Nintendo 64 | Mupen64Plus-Next / libretro | Alpha 24, manutenção |
| PlayStation 2 | PCSX2/ARMSX2 atrás da fronteira `PS2Backend` | Alpha 6, testes em aparelho |
| PSP | PPSSPP 2.0.2 / libretro | Alpha 9 em desenvolvimento (PRs abertos) |
| Wii / GameCube | Dolphin | Planejado |
| Nintendo Switch | Avaliação experimental | Longo prazo |

Cada console roda em processo isolado (`:n64`, `:ps2`, `:psp`), para que um sistema nunca derrube os outros. O PS1 permanece congelado na base validada; o N64 está estacionado em manutenção enquanto PSP e PS2 avançam.

## Downloads

Todas as builds publicadas são **pré-lançamentos de teste**, assinados com a chave de desenvolvimento do projeto:

- [PS2 Alpha 6](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.5-ps2-alpha6) — baixe `OmniCore-v0.11.5-ps2-alpha6.apk` (os demais arquivos são checksums e fontes correspondentes)
- [N64 Alpha 24](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24)
- [PS1 0.9.4 DEV](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.9.4-dev)
- [PSP Alpha 1 (preview antiga, problemas conhecidos)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/AlphaExperimental)

As builds PSP recentes (Alphas 2–9) ainda não têm release pública: são geradas pelo GitHub Actions nos PRs abertos, como artifact `OmniCore-PSP-test-APK`, até a linha ser mergeada e validada.

## Como compilar

Requisitos: Android SDK/NDK e JDK compatíveis com o projeto (`compileSdk`/`targetSdk` 36, `minSdk` 26, NDK `28.2.13676358`, C++20). O caminho suportado e validado é o **GitHub Actions**: os workflows em `.github/workflows/` compilam o APK, verificam assinatura e compatibilidade de página de 16 KB, e publicam o artifact. Builds locais seguem o mesmo Gradle do repositório (`./gradlew assembleRelease`), mas a assinatura de desenvolvimento é gerenciada pelos secrets do repositório e não acompanha o código.

## Estrutura do projeto

- `app/` — aplicativo Android (Kotlin/Compose) e hosts nativos em `app/src/main/cpp/`
- `config/` — pins de núcleos, status público e configurações de build
- `docs/` — documentação técnica por sistema
- `tools/` — scripts de sincronização e utilidades
- `.github/workflows/` — pipelines de build e validação

## Núcleos e revisões fixadas

- PCSX-ReARMed: `da2cb8ecd17fd0932ab6d94774c0522beebce6e3`
- Mupen64Plus-Next: `f275caf4b2bfa1e6d1c51636746ea793f3d80320`
- PCSX2/ARMSX2: `7f0ae7a6c689b5b36eccc61b7adb480f65c7a3a3`
- PPSSPP (linha nova, em PR): 2.0.2 — `facf1f401c5fe1cf56c66463352c80ec1f2f7419`

## Roadmap curto

1. Validar a Alpha 9 do PSP em aparelho e concluir a padronização das configurações entre sistemas.
2. Mergear a linha PSP na `main` e publicar a primeira release PSP da linha nova.
3. Otimização do PS2 com medição em aparelho (telemetria Visibility v1), sem reduzir qualidade para inflar FPS.
4. Organização geral do aplicativo.
5. Backend Vulkan do PSP somente como etapa própria, depois do caminho OpenGL ES estável.

## Política de conteúdo e firmware

O OmniCore **não inclui** ROMs, imagens de jogos, BIOS, firmware, chaves de criptografia de consoles nem assets proprietários. Traga seus próprios jogos e firmware, obtidos legalmente. Para o PS2, uma BIOS real fornecida pelo usuário é obrigatória; o OmniCore não embute nem baixa firmware da Sony.

## Direitos autorais e licenças de terceiros

**Copyright © 2026 [@mauricio-gamedev](https://github.com/mauricio-gamedev).** A identidade, a documentação e o material original do OmniCore são protegidos por direitos autorais; a visibilidade pública do repositório não coloca esse material em domínio público. Veja **[COPYRIGHT.md](COPYRIGHT.md)**.

Os componentes de terceiros (PCSX-ReARMed, Mupen64Plus-Next, PCSX2/ARMSX2, PPSSPP e dependências) permanecem sob suas próprias licenças. Veja **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.

---

**OmniCore — autoria e direitos do projeto original: [@mauricio-gamedev](https://github.com/mauricio-gamedev).**
