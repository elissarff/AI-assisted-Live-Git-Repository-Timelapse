#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"
if [[ -f .env ]]; then
  source ./loadenv.bash
fi
key_file=repository-timelapse-dev.2026-09-14.private-key.pem
if [[ -z "${GITHUB_APP_PRIVATE_KEY:-}" && -f "$key_file" ]]; then
  export GITHUB_APP_PRIVATE_KEY="$(< "$key_file")"
fi
exec ./mvnw spring-boot:run "$@"
