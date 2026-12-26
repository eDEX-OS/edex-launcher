# SPDX-License-Identifier: AGPL-3.0-or-later
# shellcheck shell=bash disable=SC2034
# eDEX Linux apps: shared settings and functions for the edex-* helpers (sourced, not run).
# Installed to ~/.edex/lib/edex-common.sh by edex-linux-setup.sh.

EDEX_HELPERS_VERSION=1
EDEX_HOME="${EDEX_HOME:-$HOME/.edex}"
EDEX_STATE="$EDEX_HOME/state"      # setup marker, display numbers, pid files
EDEX_LOGS="$EDEX_HOME/logs"
EDEX_CACHE="$EDEX_HOME/cache"
EDEX_FLAGS="$EDEX_HOME/flags"      # <app-id>.conf: extra command-line flags for an app (one line)
EDEX_DISTRO="${EDEX_DISTRO:-debian}"
EDEX_USER="${EDEX_USER:-edex}"
EDEX_DISPLAY_BASE=10               # :10, :11, ... one X display per app
: "${PREFIX:=/data/data/com.termux/files/usr}"
: "${TMPDIR:=$PREFIX/tmp}"

edex_die() { echo "edex: $*" >&2; exit 1; }

# The Termux:X11 window tag for an app id. Must match X11WindowLauncher.tagFor() in the launcher:
# lowercase, runs of anything but [a-z0-9-] become '-', trimmed, "edex-" prefix, at most 63 chars.
edex_tag() {
    local body
    body=$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -E 's/[^a-z0-9-]+/-/g; s/^-+//; s/-+$//')
    [ -n "$body" ] || body=app
    body="edex-$body"
    body="${body:0:63}"
    printf '%s' "${body%"${body##*[!-]}"}"
}

# .desktop ids edex-run accepts (same as LinuxAppJson.ID in the launcher).
edex_valid_id() { [[ "$1" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$ ]]; }

# The container's root filesystem: proot-distro 5+ (OCI) layout first, then the legacy one.
edex_rootfs() {
    local base="$PREFIX/var/lib/proot-distro"
    if [ -d "$base/containers/$EDEX_DISTRO/rootfs" ]; then
        printf '%s' "$base/containers/$EDEX_DISTRO/rootfs"
    elif [ -d "$base/installed-rootfs/$EDEX_DISTRO" ]; then
        printf '%s' "$base/installed-rootfs/$EDEX_DISTRO"
    fi
}

edex_setup_done() { [ -f "$EDEX_STATE/setup-done" ] && [ -n "$(edex_rootfs)" ]; }

# Directories with .desktop files inside the container.
edex_app_dirs() {
    local r
    r=$(edex_rootfs) || return 0
    [ -n "$r" ] || return 0
    printf '%s\n' "$r/usr/share/applications" "$r/usr/local/share/applications" \
        "$r/home/$EDEX_USER/.local/share/applications"
}

# The .desktop file for an app id, or nothing.
edex_desktop_file() {
    local d
    while IFS= read -r d; do
        [ -f "$d/$1.desktop" ] && { printf '%s' "$d/$1.desktop"; return 0; }
    done < <(edex_app_dirs)
    return 1
}

# A key from the [Desktop Entry] group (unlocalized).
edex_desktop_key() {
    awk -v key="$2" '
        /^\[/ { group = $0; next }
        group == "[Desktop Entry]" && index($0, key "=") == 1 { print substr($0, length(key) + 2); exit }
    ' "$1"
}

# The display number for a tag: stable once assigned (state file "tag number" lines).
edex_display_for() {
    local tag="$1" file="$EDEX_STATE/displays" n
    mkdir -p "$EDEX_STATE"
    touch "$file"
    n=$(awk -v t="$tag" '$1 == t { print $2; exit }' "$file")
    if [ -z "$n" ]; then
        n=$(awk -v b="$EDEX_DISPLAY_BASE" 'BEGIN { m = b - 1 } $2 > m { m = $2 } END { print m + 1 }' "$file")
        printf '%s %s\n' "$tag" "$n" >> "$file"
    fi
    printf '%s' "$n"
}

edex_pid_alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
edex_read_pid() { [ -f "$1" ] && cat "$1" 2>/dev/null; }

# Runs a shell script inside the container: pd_sh <user> <script>. The script goes through a file in the shared
# /tmp (Termux's $TMPDIR, bound by --shared-tmp), so nothing depends on how a proot-distro version quotes
# arguments after "--".
pd_sh() {
    local user="$1" script="$2" f rc
    mkdir -p "$TMPDIR"
    f=$(mktemp "$TMPDIR/edex-pd.XXXXXX")
    printf '%s\n' "$script" > "$f"
    chmod 644 "$f"
    proot-distro login "$EDEX_DISTRO" --user "$user" --shared-tmp -- /bin/sh "/tmp/${f##*/}"
    rc=$?
    rm -f "$f"
    return $rc
}

# PulseAudio over TCP on localhost, as proot-distro sets PULSE_SERVER=127.0.0.1 in the guest.
edex_ensure_pulse() {
    command -v pulseaudio >/dev/null || return 0
    pulseaudio --check 2>/dev/null && return 0
    pulseaudio --start --load="module-native-protocol-tcp auth-ip-acl=127.0.0.1 auth-anonymous=1" \
        --exit-idle-time=-1 >/dev/null 2>&1 || true
}

# Optional modules: name -> Debian package that marks it installed.
edex_module_package() {
    case "$1" in
        onlyoffice) echo onlyoffice-desktopeditors ;;
        brave) echo brave-browser ;;
        vesktop) echo vesktop ;;
        box64) echo box64 ;;
        *) return 1 ;;
    esac
}
EDEX_MODULES="onlyoffice brave vesktop box64"

# Is a Debian package installed in the container? (reads dpkg's files directly: no proot start)
edex_pkg_installed() {
    local r
    r=$(edex_rootfs)
    [ -n "$r" ] || return 1
    [ -f "$r/var/lib/dpkg/info/$1.list" ] || [ -f "$r/var/lib/dpkg/info/$1:arm64.list" ]
}

# JSON string escaping without jq (for edex-status, which must work on a half-set-up system).
edex_json_str() {
    local s="$1"
    s=${s//\\/\\\\}; s=${s//\"/\\\"}; s=${s//$'\n'/\\n}; s=${s//$'\r'/}; s=${s//$'\t'/\\t}
    printf '"%s"' "$s"
}
