#!/usr/bin/env bash
# LocQ Messenger - Ubuntu / Debian Dependency Installer & Updater
# Idempotently installs or updates all dependencies required to build, test,
# and run LocQ Messenger (Erlang/OTP, Rebar3, BlueZ/D-Bus for Bluetooth),
# then compiles the project and runs EUnit tests.
#
# Usage:
#   ./setup.sh            # Install missing dependencies, compile, and test
#   ./setup.sh --update   # Update all dependencies, compile, and test
#   ./setup.sh --skip-build

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
UPDATE=0
SKIP_BUILD=0

for arg in "$@"; do
  case "$arg" in
    --update) UPDATE=1 ;;
    --skip-build) SKIP_BUILD=1 ;;
    *) echo "Unknown option: $arg" >&2; exit 1 ;;
  esac
done

SUDO=""
if [ "$(id -u)" -ne 0 ]; then
  if command -v sudo >/dev/null 2>&1; then
    SUDO="sudo"
  else
    echo "[ERROR] Not running as root and 'sudo' is not installed." >&2
    exit 1
  fi
fi

step() { printf '\n==> %s\n' "$1"; }
ok()   { printf '    [OK] %s\n' "$1"; }
warn() { printf '    [WARN] %s\n' "$1"; }

ensure_apt_packages() {
  step "Installing/updating system & Erlang/OTP dependencies via apt..."
  export DEBIAN_FRONTEND=noninteractive
  $SUDO apt-get update -y

  local pkgs=(
    curl
    ca-certificates
    git
    build-essential
    erlang
    erlang-dev
    erlang-eunit
    erlang-crypto
    erlang-inets
    bluez
    libbluetooth-dev
    dbus
  )

  if [ "$UPDATE" -eq 1 ]; then
    $SUDO apt-get install -y --no-install-recommends --only-upgrade "${pkgs[@]}" || $SUDO apt-get install -y --no-install-recommends "${pkgs[@]}"
  else
    $SUDO apt-get install -y --no-install-recommends "${pkgs[@]}"
  fi

  ok "Erlang/OTP $(erl -noshell -eval 'io:format("~s", [erlang:system_info(otp_release)]), halt().') ready."
}

ensure_rebar3() {
  step "Checking Rebar3..."
  local target="/usr/local/bin/rebar3"
  if command -v rebar3 >/dev/null 2>&1 && [ "$UPDATE" -eq 0 ]; then
    ok "rebar3 already installed ($(command -v rebar3))"
    return
  fi

  local tmp_rebar
  tmp_rebar="$(mktemp)"
  curl -fsSL "https://s3.amazonaws.com/rebar3/rebar3" -o "$tmp_rebar"
  chmod +x "$tmp_rebar"
  if $SUDO mv "$tmp_rebar" "$target" 2>/dev/null; then
    ok "rebar3 installed to $target"
  else
    mkdir -p "$HOME/.local/bin"
    mv "$tmp_rebar" "$HOME/.local/bin/rebar3"
    export PATH="$HOME/.local/bin:$PATH"
    ok "rebar3 installed to $HOME/.local/bin/rebar3"
  fi
}

check_bluetooth() {
  step "Checking Linux Bluetooth (BlueZ) service..."
  if command -v bluetoothctl >/dev/null 2>&1; then
    ok "bluetoothctl available ($(command -v bluetoothctl))"
  else
    warn "bluetoothctl not found; LocQ will use simulation fallback."
  fi
}

build_and_test() {
  step "Compiling LocQ Messenger and running EUnit tests..."
  cd "$SCRIPT_DIR"
  mkdir -p ebin
  if [ -f native/locq_bt_linux.c ] && command -v gcc >/dev/null 2>&1; then
    gcc -O2 -o priv/locq_bt_linux native/locq_bt_linux.c -lbluetooth -lpthread 2>/dev/null && ok "Compiled native Linux Bluetooth port (priv/locq_bt_linux)." || warn "Could not compile priv/locq_bt_linux."
  fi
  [ -f src/locq_bt.erl ] && erlc -o ebin +debug_info src/locq_bt.erl
  erlc -o ebin -pa ebin +debug_info src/*.erl
  ok "Compiled source modules."

  local eunit_inc
  eunit_inc="$(erl -noshell -eval 'io:format("~s", [code:lib_dir(eunit, include)]), halt().')"
  if ls test/*.erl >/dev/null 2>&1; then
    erlc -o ebin -I "$eunit_inc" test/*.erl
    local mods=""
    for f in test/*.erl; do
      local m
      m="$(basename "$f" .erl)"
      mods="${mods:+$mods, }$m"
    done
    echo "    Running EUnit suites: $mods"
    erl -noshell -pa ebin -eval "case eunit:test([$mods], [verbose]) of ok -> halt(0); _ -> halt(1) end."
    ok "All EUnit tests passed!"
  fi
}

echo "=== LocQ Messenger Ubuntu Setup ==="
ensure_apt_packages
ensure_rebar3
check_bluetooth
if [ "$SKIP_BUILD" -eq 0 ]; then
  build_and_test
fi

echo ""
echo "Setup complete! Start LocQ Messenger web UI + node with:"
echo "  erl -pa ebin -s locq_app start"
echo "  Then open http://localhost:8080 in your browser."
