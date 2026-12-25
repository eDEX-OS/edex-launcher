# eDEX Launcher

The phone member of the eDEX family: a search-first Android launcher with the eDEX look, built on
[Kvaesitso](https://github.com/MM2-0/Kvaesitso) by MM20.

> Work in progress. Milestones: eDEX themes and looks, procedural live backgrounds, general icon-pack support,
> Aetheris integration. Upstream search, widgets and icon-pack features are kept.

- Application id: `dev.nullsect0r.edexlauncher`
- Source: https://github.com/eDEX-OS/edex-launcher
- Desktop sibling: eDEX-DE

## eDEX features

What eDEX Launcher adds on top of Kvaesitso, with how-to guides:

- [eDEX Link](docs/docs/user-guide/edex/link.md): pair the phone with eDEX on your laptop for notifications,
  calls, files, clipboard, find my phone and media, end-to-end encrypted.
- [Aetheris](docs/docs/user-guide/edex/aetheris.md): ask your Aetheris from the search bar, chat, a status
  widget on the home screen and notifications.
- [Updates](docs/docs/user-guide/edex/updates.md): how the GitHub build updates itself, and how that differs
  from Google Play.
- [Looks and backgrounds](docs/docs/user-guide/edex/looks.md): ready-made looks, eDEX colour schemes, live
  backgrounds and icon options.
- [Troubleshooting](docs/docs/user-guide/edex/troubleshooting.md): fixes for the most common problems.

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

Kvaesitso is Copyright (C) 2021–2026 MM2-0 and the Kvaesitso contributors. The upstream plugin SDK modules
(`plugins/sdk` and `core/shared`) are licensed under the Apache License 2.0. Third-party credits: `NOTICE.md`.
