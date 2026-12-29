# OmniCore

> Hub de emulação multi-sistema para Android, com runtimes isolados por console, controles touch personalizáveis e desempenho adaptado ao aparelho.

[![Android](https://img.shields.io/badge/plataforma-Android-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![PS1](https://img.shields.io/badge/PS1-v0.11.6%20R6-57D8FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.6-ps1-input2-r6)
[![N64](https://img.shields.io/badge/N64-0.10.23%20Alpha%2024-9879FF)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24)
[![PS2](https://img.shields.io/badge/PS2-0.11.5%20Alpha%206-FF6A5F)](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.5-ps2-alpha6)
![PSP](https://img.shields.io/badge/PSP-sem%20Release%20p%C3%BAblica-F6C85F)
[![Copyright](https://img.shields.io/badge/copyright-%C2%A9%202026%20%40mauricio--gamedev-6C63FF)](COPYRIGHT.md)

O **OmniCore** reúne vários consoles em um único aplicativo Android. Cada sistema tem seu próprio runtime isolado, configurações, armazenamento, política de controles e lógica de desempenho, compartilhando uma única biblioteca de jogos.

> **Projeto em desenvolvimento ativo.** As Releases públicas são pré-lançamentos de teste, não versões finais estáveis. PSP ainda não tem Release pública; trabalhos em branches, PRs e CI devem ser lidos como desenvolvimento, não como lançamentos.

<!-- OMNICORE_PUBLIC_STATUS_START -->
## Estado público atual

A página de [Releases](https://github.com/mauricio-gamedev/OmniCore/releases) reúne as versões públicas. No momento, há três Releases públicas:

| Sistema | Release pública mais recente | Estado |
|---|---|---|
| PlayStation 1 | [v0.11.6 — Adaptive Arc R6](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.6-ps1-input2-r6) | Pré-lançamento de teste; versão pública atual do PS1. |
| Nintendo 64 | [v0.10.23 — Alpha 24](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24) | Pré-lançamento de teste; linha em manutenção. |
| PlayStation 2 | [v0.11.5 — Alpha 6](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.5-ps2-alpha6) | Pré-lançamento de teste; testes em aparelho seguem em andamento. |
| PSP | **Sem Release pública** | A Alpha 14 está em validação no [Draft PR #13](https://github.com/mauricio-gamedev/OmniCore/pull/13); ainda não foi lançada. |

### Alpha 14: validação em andamento

A Alpha 14 segue no [PR #13 (Draft)](https://github.com/mauricio-gamedev/OmniCore/pull/13), sem Release ou tag pública. No commit `d0db86e`, o parser do HUD de FPS do PS1 foi corrigido para priorizar o FPS medido pelo host e preservar a última leitura válida; `-- FPS` continua como marcador inicial enquanto não há uma leitura válida. O toast de “Restaurar” no preview global também foi ajustado para indicar que o layout global foi restaurado.

O CI desse commit concluiu com sucesso no [run 52584754653](https://github.com/mauricio-gamedev/OmniCore/actions/runs/52584754653), cobrindo build, assinatura, alinhamento de página de 16 KB e verificações de escopo. Isso não substitui a validação física: a confirmação manual ainda está pendente, especialmente a investigação do crash no editor de controles. A Alpha 14, portanto, ainda não está validada em aparelho nem lançada.

**Releases, PRs e artefatos de CI são coisas diferentes:** uma Release pública é uma versão publicada na página de Releases e associada a uma tag. Um PR apresenta mudanças em revisão; os APKs baixados de uma execução do GitHub Actions são artefatos daquele workflow e não criam, por si só, uma Release ou tag.

### PSP — desenvolvimento atual

O PSP ainda não tem Release pública. A linha em desenvolvimento está em branches e PRs, incluindo a cadeia anterior de trabalho do PSP (PRs #1–#5 e #7) e o atual [Draft PR #13](https://github.com/mauricio-gamedev/OmniCore/pull/13). Esses trabalhos não devem ser confundidos com versões publicadas na `main`.

A linha de desenvolvimento documentada nos PRs inclui:

- Núcleo **PPSSPP 2.0.2** (libretro), substituindo o 1.20.4 da preview anterior;
- Importação de jogos ISO/CSO; PBP e CSO v2 pela opção “Importar como PSP”;
- Savestates com cinco slots por jogo;
- Controles touch configuráveis, incluindo analógico flutuante, editor de layout e presets;
- Opções gráficas e de desempenho fora do jogo, com presets Desempenho, Equilibrado e Qualidade;
- Medidor de desempenho com FPS, tempo de frame e quedas;
- Cheats CWCheat com importação de `cheat.db` fora do jogo, por ID real do disco;
- Correções de estabilidade reportadas na Alpha 8 para importar sem reiniciar o jogo e sair/entrar sem tela preta.

Esses recursos continuam sujeitos à revisão e validação da linha de PRs; não representam uma Release PSP pública nem garantem disponibilidade na `main`. **Vulkan não está implementado** — o host PSP usa OpenGL ES. Frame skip não é usado para inflar FPS.
<!-- OMNICORE_PUBLIC_STATUS_END -->

## Sistemas

| Sistema | Backend | Estado público |
|---|---|---|
| PlayStation 1 | PCSX-ReARMed / libretro | Release de teste v0.11.6 R6; core mantido na base PCSX-ReARMed. |
| Nintendo 64 | Mupen64Plus-Next / libretro | Alpha 24 pública; linha em manutenção. |
| PlayStation 2 | PCSX2/ARMSX2 atrás da fronteira `PS2Backend` | Alpha 6 pública; testes em aparelho em andamento. |
| PSP | PPSSPP 2.0.2 / libretro na linha em PR | Sem Release pública; em validação na cadeia de PRs. |
| Wii / GameCube | Dolphin | Planejado. |
| Nintendo Switch | Avaliação experimental | Longo prazo. |

Cada console roda em processo isolado (`:n64`, `:ps2`, `:psp`), para que um sistema nunca derrube os outros. O PS1 permanece na base PCSX-ReARMed; o N64 está em manutenção enquanto PSP e PS2 avançam.

## Downloads

As três Releases públicas são pré-lançamentos de teste, assinados com a chave de desenvolvimento do projeto. Abra a página vinculada para ver as notas, os APKs, checksums e arquivos de origem correspondentes:

- [PS1 v0.11.6 — Adaptive Arc R6](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.6-ps1-input2-r6) — `OmniCore-v0.11.6-ps1-input2-r6-alpha6-full.apk`.
- [N64 v0.10.23 — Alpha 24](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.10.23-n64-alpha24) — `OmniCore-v0.10.23-n64-alpha24-debug.apk`.
- [PS2 v0.11.5 — Alpha 6](https://github.com/mauricio-gamedev/OmniCore/releases/tag/v0.11.5-ps2-alpha6) — `OmniCore-v0.11.5-ps2-alpha6.apk`.

**PSP:** sem Release pública no momento. Um APK disponível como artefato de CI de um PR não é uma Release PSP.

## Como compilar

Requisitos: Android SDK/NDK e JDK compatíveis com o projeto (`compileSdk`/`targetSdk` 36, `minSdk` 26, NDK `28.2.13676358`, C++20). O caminho suportado e validado é o **GitHub Actions**: os workflows em `.github/workflows/` compilam o APK, verificam assinatura e compatibilidade de página de 16 KB, e publicam artefatos de CI. Builds locais seguem o mesmo Gradle do repositório (`./gradlew assembleRelease`), mas a assinatura de desenvolvimento é gerenciada pelos secrets do repositório e não acompanha o código. Artefatos de workflow ficam associados à execução e não substituem uma Release pública.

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
- PPSSPP (linha em PR): 2.0.2 — `facf1f401c5fe1cf56c66463352c80ec1f2f7419`

## Roadmap curto

1. Concluir a validação manual da Alpha 14 no PR #13, incluindo o comportamento do HUD de FPS do PS1.
2. Revisar e validar a linha PSP antes de qualquer futura Release pública.
3. Otimizar o PS2 com medição em aparelho (telemetria Visibility v1), sem reduzir qualidade para inflar FPS.
4. Organização geral do aplicativo.
5. Backend Vulkan do PSP somente como etapa própria, depois do caminho OpenGL ES estável.

## Política de conteúdo e firmware

O OmniCore **não inclui** ROMs, imagens de jogos, BIOS, firmware, chaves de criptografia de consoles nem assets proprietários. Traga seus próprios jogos e firmware, obtidos legalmente. Para o PS2, uma BIOS real fornecida pelo usuário é obrigatória; o OmniCore não embute nem baixa firmware da Sony.

## Direitos autorais e licenças de terceiros

**Copyright © 2026 [@mauricio-gamedev](https://github.com/mauricio-gamedev).** A identidade, a documentação e o material original do OmniCore são protegidos por direitos autorais; a visibilidade pública do repositório não coloca esse material em domínio público. Veja **[COPYRIGHT.md](COPYRIGHT.md)**.

Os componentes de terceiros (PCSX-ReARMed, Mupen64Plus-Next, PCSX2/ARMSX2, PPSSPP e dependências) permanecem sob suas próprias licenças. Veja **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.

---

**OmniCore — autoria e direitos do projeto original: [@mauricio-gamedev](https://github.com/mauricio-gamedev).**
