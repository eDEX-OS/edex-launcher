# eDEX Launcher

The phone member of the eDEX family: a search-first Android launcher with the eDEX look, built on
[Kvaesitso](https://github.com/MM2-0/Kvaesitso) by MM20.

> Work in progress. Milestones: eDEX themes and looks, procedural live backgrounds, general icon-pack support,
> Aetheris integration. Upstream search, widgets and icon-pack features are kept.

- Application id: `dev.nullsect0r.edexlauncher`
- Source: https://github.com/eDEX-OS/edex-launcher
- Desktop sibling: eDEX-DE

## Building

```
./gradlew :app:app:assembleDefaultDebug
```

Requires JDK 21 and the Android SDK (`local.properties` with `sdk.dir`). API keys (weather, maps) are read from
local properties / CI secrets and are never committed.

## Licence

eDEX additions (`edex/`): **AGPL-3.0-or-later** (see `LICENSE`). Files originating from Kvaesitso remain
**GPL-3.0-or-later** (`LICENSES/`), see `NOTICE.md` and `REUSE.toml`. Every change to an upstream file is listed
in `PATCHES.md`. Based on Kvaesitso by MM20; not endorsed by that project.
