# Brief: eDEX Launcher on the unified eDEX site (M6)

For the aricummings.com site agent. The launcher agent stays out of that repo (one agent per repo).

**Goal.** Extend the existing eDEX tenant (edex.aricummings.com, branch `edex-tenant`) into one eDEX ecosystem
site: eDEX-DE (desktop) + eDEX Launcher (phone) + Aetheris. Not a second site. Follow the monorepo's
unification/design-system rules: one shared token file, only the accent differs; this site uses eDEX blue
`#00d4ff` for both products. Register the launcher as a product/project (e.g. in `packages/brand/projects.ts`)
the same way eDEX-DE is.

**Pages**
- Home: the ecosystem story (desktop, phone, Aetheris), one CTA per product.
- eDEX-DE page (already exists; keep).
- eDEX Launcher page: what it is (search-first Android launcher with the eDEX look), the five looks
  (Hybrid, Classic eDEX, Modern, Minimal, Stock), 13 shared themes, procedural live backgrounds, general
  icon-pack support with theme tint, optional Aetheris pairing (own device, "Ask Aetheris" from search,
  status widget). Screens: `edex/store/graphics/phone-1..4.png`, icon `icon-512.png`, feature graphic
  `feature-1024x500.png` (all in github.com/eDEX-OS/edex-launcher).
- Download: GitHub release https://github.com/eDEX-OS/edex-launcher/releases/latest (APK + SHA256SUMS).
  Google Play: "closed test" note only (no public Play link yet).
- Source + licence: github.com/eDEX-OS/edex-launcher, AGPL-3.0-or-later; upstream files GPL-3.0-or-later;
  credit "Based on Kvaesitso by MM20" (not endorsed by that project).
- Themes gallery (shared palettes: eDEX, Amber, Apollo, Blade, Cyborg, Horizon, Interstellar, Matrix, Navy,
  Nord, Purple, Red, Tron).
- Docs/changelogs for both products (launcher: GitHub releases of eDEX-OS/edex-launcher).
- Privacy page for the launcher: text from `edex/store/privacy.md`. The Play listing will point its privacy
  policy at this page once live (tell the launcher agent the URL).

**Rules**
- Public contact address: contact@aricummings.com only. Never show ari@arigreenecummings.com.
- Never name any specific icon pack (say "icon packs" / "any installed icon pack").
- No Evo X Live photos or other third-party wallpapers; use the procedural screenshots above.
- Done when: Lighthouse ≥95, AA contrast, the monorepo's tests pass, reads as a production product site.
