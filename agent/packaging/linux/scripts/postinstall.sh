#!/bin/sh
set -eu

if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  systemctl daemon-reload >/dev/null 2>&1 || true
  systemctl enable flowloomd.service >/dev/null 2>&1 || true
  if systemctl is-active --quiet flowloomd.service; then
    systemctl restart flowloomd.service >/dev/null 2>&1 || true
  else
    systemctl start flowloomd.service >/dev/null 2>&1 || true
  fi
fi
