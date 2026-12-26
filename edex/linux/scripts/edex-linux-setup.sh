#!/data/data/com.termux/files/usr/bin/bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# eDEX Launcher "Linux apps" setup for Termux. Safe to run again: every step checks before it changes anything.
#
#   curl -fsSL https://raw.githubusercontent.com/eDEX-OS/edex-launcher/main/edex/linux/scripts/edex-linux-setup.sh | bash
#
# What it does: Termux packages (Termux:X11 server, PulseAudio, proot-distro, ...), allow-external-apps = true so
# eDEX Launcher may send RUN_COMMAND intents, a Debian trixie container with a normal user and base packages, and
# the helpers edex-run / edex-apps / edex-stop / edex-status in ~/.edex/bin.
#
# Later, from the launcher (over RUN_COMMAND):  edex-linux-setup --add|--remove onlyoffice|brave|vesktop|box64
# Options: --storage (also run termux-setup-storage), --helpers-only (just refresh the helpers), --help.
set -euo pipefail

EDEX_LINUX_BASE="${EDEX_LINUX_BASE:-https://raw.githubusercontent.com/eDEX-OS/edex-launcher/main/edex/linux/scripts}"
HELPERS="edex-run edex-apps edex-stop edex-status"
EDEX_HOME="${EDEX_HOME:-$HOME/.edex}"

say() { printf '\033[1;32m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33mwarning:\033[0m %s\n' "$*" >&2; }
die() { printf '\033[1;31merror:\033[0m %s\n' "$*" >&2; exit 1; }

if [ -z "${PREFIX:-}" ] || [[ "$PREFIX" != *com.termux* ]]; then die "run this inside Termux (F-Droid or GitHub build)"; fi
[ "$(id -u)" != 0 ] || die "don't run this as root"

# ---------------------------------------------------------------------------------------------------- helpers
# Copies the helpers from next to this script (a checkout) or downloads them from $EDEX_LINUX_BASE.
install_helpers() {
    local src="" self="${BASH_SOURCE[0]:-}" f tmp
    if [ -n "$self" ] && [ -f "$self" ] && [ -f "$(dirname "$self")/edex-common.sh" ]; then
        src=$(cd "$(dirname "$self")" && pwd)
    fi
    mkdir -p "$EDEX_HOME/bin" "$EDEX_HOME/lib" "$EDEX_HOME/state" "$EDEX_HOME/logs" "$EDEX_HOME/cache" "$EDEX_HOME/flags"
    tmp=$(mktemp -d "${TMPDIR:-$PREFIX/tmp}/edex-helpers.XXXXXX")
    for f in edex-common.sh edex-linux-setup.sh $HELPERS; do
        if [ -n "$src" ]; then
            cp "$src/$f" "$tmp/$f"
        else
            curl -fsSL "$EDEX_LINUX_BASE/$f" -o "$tmp/$f" || { rm -rf "$tmp"; die "couldn't download $f"; }
        fi
        # Rewrite the shebang to this Termux's bash (works for any $PREFIX).
        sed -i "1s|^#!.*bash.*|#!$PREFIX/bin/bash|" "$tmp/$f"
    done
    install -m 0644 "$tmp/edex-common.sh" "$EDEX_HOME/lib/edex-common.sh"
    install -m 0755 "$tmp/edex-linux-setup.sh" "$EDEX_HOME/bin/edex-linux-setup"
    for f in $HELPERS; do install -m 0755 "$tmp/$f" "$EDEX_HOME/bin/$f"; done
    rm -rf "$tmp"
}

# --------------------------------------------------------------------------------------------- termux packages
termux_packages() {
    export DEBIAN_FRONTEND=noninteractive
    local apt_opts=(-y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold)
    say "Updating Termux packages"
    pkg update "${apt_opts[@]}" || apt-get update
    pkg upgrade "${apt_opts[@]}"
    if [ ! -f "$PREFIX/etc/apt/sources.list.d/x11.list" ]; then
        pkg install "${apt_opts[@]}" x11-repo
        pkg update "${apt_opts[@]}"
    fi
    local want=(termux-x11-nightly pulseaudio proot-distro virglrenderer-android termux-api jq librsvg curl) missing=()
    local p
    for p in "${want[@]}"; do dpkg -s "$p" >/dev/null 2>&1 || missing+=("$p"); done
    if [ ${#missing[@]} -gt 0 ]; then
        say "Installing ${missing[*]}"
        pkg install "${apt_opts[@]}" "${missing[@]}"
    fi
}

# Lets eDEX Launcher (which holds com.termux.permission.RUN_COMMAND) run commands in Termux.
allow_external_apps() {
    local props="$HOME/.termux/termux.properties"
    mkdir -p "$HOME/.termux"
    touch "$props"
    if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*[=:][[:space:]]*true[[:space:]]*$' "$props"; then
        return 0
    fi
    say "Enabling allow-external-apps in $props"
    sed -i -E '/^[[:space:]]*#?[[:space:]]*allow-external-apps[[:space:]]*[=:]/d' "$props"
    printf '\n# eDEX Launcher Linux apps (edex-linux-setup)\nallow-external-apps = true\n' >> "$props"
    if command -v termux-reload-settings >/dev/null; then termux-reload-settings || true; fi
}

# ------------------------------------------------------------------------------------------------- container
# proot-distro 5+ installs OCI images ("debian:trixie"); the older bash version only knows plugin names.
container() {
    if [ -z "$(edex_rootfs)" ]; then
        say "Installing Debian trixie (arm64) with proot-distro (a few hundred MB)"
        if proot-distro search --help >/dev/null 2>&1; then
            proot-distro install debian:trixie --name "$EDEX_DISTRO"
        else
            proot-distro install debian   # the legacy plugin tracks Debian stable (trixie since 2025)
        fi
    fi
    local r os
    r=$(edex_rootfs)
    [ -n "$r" ] || die "proot-distro didn't create the $EDEX_DISTRO container"
    # shellcheck source=/dev/null
    os=$(. "$r/etc/os-release" 2>/dev/null && echo "${VERSION_CODENAME:-?}")
    [ "$os" = trixie ] || warn "the container is Debian '$os', not trixie; continuing"

    say "Debian base packages and user '$EDEX_USER'"
    pd_sh root "
        set -e
        export DEBIAN_FRONTEND=noninteractive
        id -u $EDEX_USER >/dev/null 2>&1 || useradd -m -s /bin/bash -G audio,video $EDEX_USER
        need=''
        for p in dbus-x11 fonts-noto-core fonts-noto-color-emoji xdg-utils ca-certificates curl gnupg hicolor-icon-theme; do
            dpkg -s \$p >/dev/null 2>&1 || need=\"\$need \$p\"
        done
        if [ -n \"\$need\" ]; then
            apt-get update
            apt-get install -y --no-install-recommends \$need
        fi
        mkdir -p /home/$EDEX_USER/.local/share/applications
        chown -R $EDEX_USER: /home/$EDEX_USER/.local
    "
}

# --------------------------------------------------------------------------------------------- optional modules
# Writes the per-app flags edex-run appends (Chromium/Electron need --no-sandbox: proot has no browser sandbox).
app_flags() { printf '%s\n' "$2" > "$EDEX_HOME/flags/$1.conf"; }

# A GitHub release asset URL (latest release) matching a regex.
latest_asset() {
    curl -fsSL "https://api.github.com/repos/$1/releases/latest" |
        jq -r --arg re "$2" '[.assets[] | select(.name | test($re))][0].browser_download_url // empty'
}

install_deb_url() {
    local url="$1"
    [ -n "$url" ] || die "no download found"
    pd_sh root "set -e; export DEBIAN_FRONTEND=noninteractive; apt-get update
        curl -fL --retry 3 -o /tmp/edex-module.deb '$url'
        apt-get install -y /tmp/edex-module.deb; rm -f /tmp/edex-module.deb"
}

add_module() {
    edex_setup_done || die "run the full setup first"
    case "$1" in
        onlyoffice)
            say "OnlyOffice Desktop Editors (arm64 .deb)"
            install_deb_url "$(latest_asset ONLYOFFICE/DesktopEditors '^onlyoffice-desktopeditors_arm64\.deb$')"
            app_flags onlyoffice-desktopeditors "--no-sandbox"
            ;;
        brave)
            say "Brave (Brave's apt repository, arm64)"
            pd_sh root 'set -e; export DEBIAN_FRONTEND=noninteractive
                curl -fsSLo /usr/share/keyrings/brave-browser-archive-keyring.gpg \
                    https://brave-browser-apt-release.s3.brave.com/brave-browser-archive-keyring.gpg
                echo "deb [signed-by=/usr/share/keyrings/brave-browser-archive-keyring.gpg arch=arm64] https://brave-browser-apt-release.s3.brave.com/ stable main" \
                    > /etc/apt/sources.list.d/brave-browser-release.list
                apt-get update; apt-get install -y brave-browser'
            app_flags brave-browser "--no-sandbox --disable-gpu --ozone-platform=x11"
            ;;
        vesktop)
            say "Vesktop (Discord client, arm64 .deb)"
            install_deb_url "$(latest_asset Vencord/Vesktop '^vesktop_.*_arm64\.deb$')"
            app_flags vesktop "--no-sandbox --ozone-platform=x11"
            ;;
        box64)
            say "box64 (x86_64 emulation, advanced)"
            pd_sh root 'export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y box64' ||
                die "box64 isn't available from Debian for this container"
            ;;
        *) die "unknown module '$1' (onlyoffice, brave, vesktop, box64)" ;;
    esac
    say "$1 installed"
}

remove_module() {
    edex_setup_done || die "run the full setup first"
    local pkgname
    pkgname=$(edex_module_package "$1") || die "unknown module '$1'"
    say "Removing $1"
    "$EDEX_HOME/bin/edex-stop" "$pkgname" >/dev/null 2>&1 || true
    pd_sh root "export DEBIAN_FRONTEND=noninteractive; apt-get purge -y $pkgname && apt-get autoremove -y"
    if [ "$1" = brave ]; then pd_sh root "rm -f /etc/apt/sources.list.d/brave-browser-release.list"; fi
    rm -f "$EDEX_HOME/flags/$pkgname.conf"
    say "$1 removed"
}

# ------------------------------------------------------------------------------------------------------- main
full_setup() {
    local storage="$1"
    termux_packages
    allow_external_apps
    if [ "$storage" = 1 ] && [ ! -d "$HOME/storage" ]; then
        say "Asking for storage access (confirm the Android dialog)"
        termux-setup-storage || warn "termux-setup-storage failed; /sdcard won't be shared"
    fi
    install_helpers
    # shellcheck source=edex-common.sh
    . "$EDEX_HOME/lib/edex-common.sh"
    container
    printf 'version=%s\ndate=%s\n' "$EDEX_HELPERS_VERSION" "$(date -u +%FT%TZ)" > "$EDEX_STATE/setup-done"
    say "Done. Back in eDEX Launcher: Settings > Integrations > Linux apps."
    cat <<'TIP'

Two Android settings the launcher can't change for you:
  * Android 14+: Developer options > "Disable child process restrictions" (otherwise Android kills
    the X server and apps with "signal 9"). Over adb instead:
        adb shell settings put global settings_enable_monitor_phantom_procs false
  * Battery: set Termux and Termux:X11 to "Unrestricted".
TIP
}

load_common() {
    [ -f "$EDEX_HOME/lib/edex-common.sh" ] || die "eDEX helpers missing: run the full setup first"
    # shellcheck source=edex-common.sh
    . "$EDEX_HOME/lib/edex-common.sh"
}

main() {
    local storage=0 action=setup module=""
    while [ $# -gt 0 ]; do
        case "$1" in
            --add|--remove) action="${1#--}"; module="${2:-}"; [ -n "$module" ] || die "$1 needs a module"; shift ;;
            --storage) storage=1 ;;
            --helpers-only) action=helpers ;;
            -h|--help) sed -n '2,13p' "${BASH_SOURCE[0]:-/dev/null}" 2>/dev/null || true; exit 0 ;;
            *) die "unknown option $1" ;;
        esac
        shift
    done
    case "$action" in
        setup) full_setup "$storage" ;;
        helpers) install_helpers; say "helpers updated" ;;
        add) load_common; add_module "$module" ;;
        remove) load_common; remove_module "$module" ;;
    esac
}

main "$@"
