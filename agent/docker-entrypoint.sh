#!/usr/bin/env bash
set -euo pipefail

HOME_DIR="${FLOWLOOM_AGENT_HOME:-/data}"
mkdir -p "$HOME_DIR"

flowloomd --home "$HOME_DIR" "$@" &
DAEMON_PID=$!

cleanup() {
  if kill -0 "$DAEMON_PID" 2>/dev/null; then
    kill -TERM "$DAEMON_PID" 2>/dev/null || true
    wait "$DAEMON_PID" 2>/dev/null || true
  fi
}
trap cleanup INT TERM

wait_for_ipc() {
  for _ in $(seq 1 40); do
    if ! kill -0 "$DAEMON_PID" 2>/dev/null; then
      wait "$DAEMON_PID"
      return $?
    fi
    if flowloom tag list >/dev/null 2>&1; then
      return 0
    fi
    sleep 0.5
  done
  return 1
}

if ! grep -q 'url[[:space:]]*=' "$HOME_DIR/config.toml" 2>/dev/null; then
  if [[ -n "${FLOWLOOM_CORE_URL:-}" && -n "${FLOWLOOM_REGISTER_TOKEN:-}" ]]; then
    wait_for_ipc
    flowloom register --url "$FLOWLOOM_CORE_URL" --token "$FLOWLOOM_REGISTER_TOKEN"
  fi
fi

if [[ -n "${FLOWLOOM_AGENT_TAGS:-}" ]]; then
  wait_for_ipc
  IFS=',' read -r -a RAW_TAGS <<< "${FLOWLOOM_AGENT_TAGS}"
  CLEAN_TAGS=()
  for t in "${RAW_TAGS[@]}"; do
    t_trimmed="$(printf '%s' "$t" | xargs)"
    if [[ -n "$t_trimmed" ]]; then
      CLEAN_TAGS+=("$t_trimmed")
    fi
  done
  if [[ ${#CLEAN_TAGS[@]} -gt 0 ]]; then
    flowloom tag set "${CLEAN_TAGS[@]}"
  fi
fi

wait "$DAEMON_PID"
