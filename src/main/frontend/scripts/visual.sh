#!/usr/bin/env bash
# Visual regression of every Storybook story, inside the Playwright container whose version
# matches package.json. Same command locally and in CI, so baselines are comparable everywhere.
#
#   pnpm test:visual            compare with visual/baselines/
#   pnpm test:visual -u         accept the current rendering as the new baselines
#
# Needs only Docker or Podman on the host: dependencies are installed inside the container (into a named
# volume), so a macOS or Windows checkout's native node_modules are never used.
set -euo pipefail

UI_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PW_VERSION="$(node -p "require('$UI_DIR/package.json').devDependencies.playwright")"
IMAGE="mcr.microsoft.com/playwright:v${PW_VERSION}-noble"
PNPM_SPEC="$(node -p "require('$UI_DIR/package.json').packageManager")"

# Docker, or Podman where Docker is absent (the arguments below are common to both).
# CONTAINER_ENGINE=podman picks Podman even where both are installed.
engine="${CONTAINER_ENGINE:-}"
if [[ -z "$engine" ]]; then
  if command -v docker >/dev/null 2>&1; then engine=docker
  elif command -v podman >/dev/null 2>&1; then engine=podman
  fi
fi
if [[ -z "$engine" ]] || ! command -v "$engine" >/dev/null 2>&1; then
  echo "pnpm test:visual needs Docker or Podman (it runs in $IMAGE)." >&2
  exit 1
fi

tty_flag=()
[[ -t 1 ]] && tty_flag=(-t)

# Files written in the container are handed back to the caller's uid. Rootless Podman already maps
# container root to the caller, where a chown to the host uid would land on a subordinate id. A
# `docker` that is Podman underneath (an alias or podman-docker) counts as Podman.
owner_uid="$(id -u)"; owner_gid="$(id -g)"
if "$engine" --version 2>/dev/null | grep -qi podman; then owner_uid=0; owner_gid=0; fi

# Behind a TLS-intercepting proxy, the host's extra CA bundle is handed to the container's npm/pnpm.
ca_args=()
if [[ -n "${NODE_EXTRA_CA_CERTS:-}" && -f "$NODE_EXTRA_CA_CERTS" ]]; then
  ca_args=(-v "$NODE_EXTRA_CA_CERTS":/etc/ssl/extra-ca.crt:ro -e NODE_EXTRA_CA_CERTS=/etc/ssl/extra-ca.crt)
fi

# Runs as root so the named volumes are writable, then hands written files back to the caller.
# ${a[@]+"${a[@]}"}: an empty array is "unbound" under set -u in Bash < 4.4 (macOS ships 3.2).
exec "$engine" run --rm ${tty_flag[@]+"${tty_flag[@]}"} ${ca_args[@]+"${ca_args[@]}"} --ipc=host \
  -v "$UI_DIR":/work \
  -v sgw-visual-node-modules:/work/node_modules \
  -v sgw-visual-pnpm-store:/pnpm-store \
  -w /work \
  -e CI="${CI:-}" -e TZ=UTC -e LANG=en_US.UTF-8 -e PNPM_SPEC="$PNPM_SPEC" \
  -e HOST_UID="$owner_uid" -e HOST_GID="$owner_gid" \
  "$IMAGE" \
  bash -c '
    set -uo pipefail
    # The image ships Node without corepack; install the pnpm that package.json pins.
    npm install --global --silent "$PNPM_SPEC" || exit 1
    pnpm config set store-dir /pnpm-store >/dev/null
    pnpm install --frozen-lockfile || exit 1
    pnpm exec vitest run --project visual --outputFile.junit=test-results/visual-junit.xml "$@"
    status=$?
    chown -R "$HOST_UID:$HOST_GID" visual test-results 2>/dev/null || true
    exit $status
  ' visual "$@"
