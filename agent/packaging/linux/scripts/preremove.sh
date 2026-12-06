#!/bin/sh
set -eu

case "${1:-}" in
  upgrade|failed-upgrade|deconfigure|1)
    exit 0
    ;;
esac

if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  systemctl stop flowloomd.service >/dev/null 2>&1 || true
  systemctl disable flowloomd.service >/dev/null 2>&1 || true
fi
