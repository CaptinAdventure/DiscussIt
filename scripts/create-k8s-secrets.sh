#!/usr/bin/env bash
# Creates the discussit-secrets Secret: JWT keys and random database/broker passwords.
# Set StreamingServer API and callback keys separately from the independently deployed media service.
# Usage: scripts/create-k8s-secrets.sh [namespace] (set SMTP_PASSWORD to include it)
set -euo pipefail

NAMESPACE="${1:-discussit}"
WORKDIR="$(mktemp -d)"
trap 'rm -rf "$WORKDIR"' EXIT

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$WORKDIR/jwt-private.pem" 2>/dev/null
openssl pkey -in "$WORKDIR/jwt-private.pem" -pubout -out "$WORKDIR/jwt-public.pem"

kubectl get namespace "$NAMESPACE" >/dev/null 2>&1 || kubectl create namespace "$NAMESPACE"

if kubectl -n "$NAMESPACE" get secret discussit-secrets >/dev/null 2>&1; then
  echo "Secret discussit-secrets already exists in $NAMESPACE; delete it first to rotate." >&2
  exit 1
fi

kubectl -n "$NAMESPACE" create secret generic discussit-secrets \
  --from-file=JWT_PRIVATE_KEY="$WORKDIR/jwt-private.pem" \
  --from-file=JWT_PUBLIC_KEY="$WORKDIR/jwt-public.pem" \
  --from-literal=DB_PASSWORD="$(openssl rand -hex 24)" \
  --from-literal=MEDIA_DB_WRITER_PASSWORD="$(openssl rand -hex 24)" \
  --from-literal=MEDIA_ACL_DB_PASSWORD="$(openssl rand -hex 24)" \
  --from-literal=RABBITMQ_PASSWORD="$(openssl rand -hex 24)" \
  --from-literal=SMTP_PASSWORD="${SMTP_PASSWORD:-}" \
  --from-literal=SMTP_PASSWORD="${SMTP_PASSWORD:-}"

echo "Created secret discussit-secrets in namespace $NAMESPACE"
