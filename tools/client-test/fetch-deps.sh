#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
args=()
if [[ "${1:-}" == "--force" ]]; then
  args+=(--refresh-dependencies)
fi
exec ./gradlew compileJava "${args[@]}"
