#!/bin/bash
set -euo pipefail

# One-line curl-friendly installer for Omalexy.
# Usage:
#   bash <(curl -fsSL https://raw.githubusercontent.com/10tor/omalexy/main/install.sh)
#   bash <(curl -fsSL https://raw.githubusercontent.com/10tor/omalexy/main/install.sh) --full

REPO_SLUG="${OMALEXY_REPO:-10tor/omalexy}"
REPO_URL="https://github.com/${REPO_SLUG}.git"
TARGET_DIR="${OMALEXY_DIR:-$HOME/Work/omalexy}"
FULL_SYSTEM=0
PASS_ARGS=()

for arg in "$@"; do
    case "$arg" in
        --full)
            FULL_SYSTEM=1
            ;;
        *)
            PASS_ARGS+=("$arg")
            ;;
    esac
done

log() { printf '\n\033[1;34m==>\033[0m \033[1m%s\033[0m\n' "$*"; }

# Determine if we are already running from an Omalexy checkout.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ ! -f "$SCRIPT_DIR/CMakeLists.txt" ] || [ ! -x "$SCRIPT_DIR/bin/build-dotfile" ]; then
    if ! command -v git >/dev/null 2>&1; then
        if command -v pacman >/dev/null 2>&1; then
            log "Installing git"
            sudo pacman -S --needed --noconfirm git </dev/tty
        else
            echo "Error: git is required to clone $REPO_SLUG" >&2
            exit 1
        fi
    fi

    mkdir -p "$(dirname "$TARGET_DIR")"
    if [ -d "$TARGET_DIR/.git" ]; then
        log "Updating existing Omalexy checkout in $TARGET_DIR"
        git -C "$TARGET_DIR" pull --ff-only
    else
        log "Cloning $REPO_SLUG into $TARGET_DIR"
        if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
            gh repo clone "$REPO_SLUG" "$TARGET_DIR"
        else
            git clone --depth 1 "$REPO_URL" "$TARGET_DIR"
        fi
    fi

    chmod +x "$TARGET_DIR/install.sh"
    exec "$TARGET_DIR/install.sh" "$@" </dev/tty
fi

if [ "$FULL_SYSTEM" -eq 1 ]; then
    SETUP_REPO="${OMARCHY_SETUP_REPO:-10tor/omarchy-setup}"
    SETUP_DIR="${OMARCHY_SETUP_DIR:-$HOME/Work/omarchy-setup}"
    mkdir -p "$(dirname "$SETUP_DIR")"
    if [ -d "$SETUP_DIR/.git" ]; then
        log "Updating $SETUP_REPO in $SETUP_DIR"
        git -C "$SETUP_DIR" pull --ff-only || true
    else
        log "Cloning $SETUP_REPO into $SETUP_DIR"
        if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
            gh repo clone "$SETUP_REPO" "$SETUP_DIR"
        else
            git clone --depth 1 "https://github.com/${SETUP_REPO}.git" "$SETUP_DIR"
        fi
    fi
    chmod +x "$SETUP_DIR/install.sh"
    exec "$SETUP_DIR/install.sh" --omalexy-dir "$SCRIPT_DIR" "${PASS_ARGS[@]}"
fi

log "Building self-contained ~/.omalexy dotfile"
"$SCRIPT_DIR/bin/build-dotfile" "$HOME/.omalexy"

log "Running ~/.omalexy installer"
exec "$HOME/.omalexy" --source-dir "$SCRIPT_DIR" "${PASS_ARGS[@]}"
