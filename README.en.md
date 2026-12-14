# YSM Epic Fight Compat

[简体中文](README.md) · English · [Download stable](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest) · [Download pre-release](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.11.0-rc.7) · [Changelog](CHANGELOG.md)

Use **Epic Fight combat animations with your Yes Steve Model (YSM) character**. Leaving combat mode returns rendering to YSM.

## Install

Use **Minecraft 1.20.1 · Forge 47.x · Java 17**. Install [Epic Fight](https://modrinth.com/mod/epic-fight/version/20.14.17-mc1.20.1-forge) and [official YSM](https://modrinth.com/mod/yes-steve-model/version/Zqooxsd2) or one compatible fork first.

| Component | Version |
| --- | --- |
| Epic Fight | 20.14.17 recommended, declared range `[20.14.17,20.15)` |
| YSM | Choose one of official 2.6.5, OpenYSM or ModernYSM. Declared range `[2.6,2.7)` |
| Maid integration | Optional. See [dependencies](docs/DEPENDENCIES.en.md) for Touhou Little Maid, EFTLM and Avalon |

1. Open [GitHub Releases](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest) and download only the **`-all.jar`** under **Assets**.
2. Place the JAR in the instance's `mods/` folder. Move the previous bridge JAR out when upgrading. Keep source archives and checksums out of `mods/`.
3. Select a model in YSM and switch to Epic Fight combat mode. First use triggers background conversion, so the default humanoid may appear briefly.

**Multiplayer** automatic downloads require compatible builds on both the server and client. Missing or mismatched packages go to `config/ysm_epicfight_compat/server_models/`, leaving your local YSM models intact. The server excludes auth models by default.

## Public pre-release

[**V1.11.0-rc.7**](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.11.0-rc.7) keeps same-name skins separate, respects the declared default and prevents stale textures after failed replacements. It includes WebP and AVIF decoders and layered skirt collision. Back up your previous JAR and configuration before testing. [Setup and checks](docs/releases/1.11.0-rc.7.md) · [Profile format](docs/SKINNING.md)

**Known limits**　Connected skirts require a matching local profile. Other models keep their existing binding and physics. High kicks and falls may still cause clipping or stretching. Use the stable release above for regular play.

## Documentation

| Goal | Start here |
| --- | --- |
| Troubleshoot models, textures, customization or shaders | [Settings and troubleshooting](docs/USAGE.en.md) |
| Find older releases or report an issue | [Release history](CHANGELOG.md) · [Issues](https://github.com/HSZK2017/ysm_epicfight_compat/issues) |
| Build or change the code | [Developer guide](docs/DEVELOPMENT.en.md) · [Architecture](docs/ARCHITECTURE.en.md) · [Technical reference](docs/technical-reference.en.md) |
| Verify and publish a build | [Testing](docs/TESTING.en.md) · [Audit in Chinese](review/repair-effect-audit-2026-12-12.md) · [Release checklist](docs/RELEASING.md) |

Project code is [MIT licensed](LICENSE). Third-party mods and models retain their own terms.
