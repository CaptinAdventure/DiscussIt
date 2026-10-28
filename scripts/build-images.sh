#!/usr/bin/env bash
# Builds all container images. Usage: scripts/build-images.sh [registry-prefix] [tag]
set -euo pipefail

PREFIX="${1:-discussit}"
TAG="${2:-latest}"
cd "$(dirname "$0")/.."

for module in auth-service gateway chat-service notification-service guild-pages media-service; do
  docker build --build-arg MODULE="$module" -t "$PREFIX/$module:$TAG" .
done
docker build -t "$PREFIX/web:$TAG" web
