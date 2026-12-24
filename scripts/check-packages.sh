#!/usr/bin/env bash
# Copyright 2026 The radiusward Authors
# SPDX-License-Identifier: Apache-2.0
#
# Checks the console's packages end to end (needs Docker; not part of ./mvnw verify):
#   1. the image with Compose, in setup mode: healthy, the database password from a secret file, every page leads to
#      /setup, the token file is there, the admin tool works inside the container;
#   2. the same with the first admin from settings: no setup mode, the admin exists with a temporary password;
#   3. the single jar (./mvnw -Pdist) through bin/radiusward-console against that database, password from a file.
# Uses ports 18080, 18081 and 15432 on localhost and removes everything it made, also when a step fails.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
# under the repository, not /tmp: Docker on macOS (Colima, Docker Desktop) shares only the home folder
mkdir -p target
work=$(mktemp -d "$root/target/check-packages.XXXXXX")
project=rwc-check
if docker compose version >/dev/null 2>&1; then compose=(docker compose); else compose=(docker-compose); fi
jar_pid=

cleanup() {
    [ -n "$jar_pid" ] && kill "$jar_pid" 2>/dev/null || true
    "${compose[@]}" -p "$project" -f deploy/compose/compose.yaml -f "$work/override.yaml" down -v >/dev/null 2>&1 || true
    rm -rf "$work"
}
trap cleanup EXIT

step() { printf '\n== %s\n' "$*"; }
fail() { echo "FAILED: $*" >&2; exit 1; }
up() { CONSOLE_SECRETS="$work/secrets" CONSOLE_PORT=18080 "${compose[@]}" -p "$project" -f deploy/compose/compose.yaml -f "$work/override.yaml" "$@"; }
wait_ready() {
    for _ in $(seq 1 120); do curl -sf "$1/q/health/ready" >/dev/null && return 0; sleep 0.5; done
    return 1
}

step "build: fast-jar and image"
./mvnw -q package -DskipTests
docker build -q -f deploy/docker/Dockerfile -t radiusward-console:check . >/dev/null

mkdir -m 0700 "$work/secrets"
openssl rand -base64 24 > "$work/secrets/console_db"
openssl rand -base64 18 > "$work/secrets/console_admin"
chmod 0644 "$work/secrets/"*
cat > "$work/override.yaml" <<YAML
services:
  console-db:
    ports: ["127.0.0.1:15432:5432"]
  console:
    image: radiusward-console:check
YAML

step "1. Compose, setup mode"
up up -d --wait >/dev/null
wait_ready http://127.0.0.1:18080 || fail "the console is not ready"
[ "$(docker inspect -f '{{.State.Health.Status}}' "$(up ps -q console)")" = healthy ] || fail "the image's health check"
location=$(curl -s -o /dev/null -w '%{redirect_url}' http://127.0.0.1:18080/login)
[[ "$location" == */setup ]] || fail "/login should lead to /setup, got '$location'"
# outputs are captured first: grep -q stops reading early, and pipefail would count the writer's broken pipe
mode=$(up exec -T console sh -c 'test -s /var/lib/radiusward-console/setup-token && stat -c %a /var/lib/radiusward-console/setup-token')
[ "$mode" = 600 ] || fail "setup-token missing or not 0600 ($mode)"
listed=$(up exec -T console radiusward-console admin list 2>/dev/null) || fail "admin tool in the container"
grep -q '^NAME' <<<"$listed" || fail "admin tool output: $listed"
echo "ok: healthy, setup mode, token 0600, admin tool"

step "2. Compose, first admin from settings"
cat >> "$work/override.yaml" <<YAML
    environment:
      CONSOLE_INITIAL_ADMIN_NAME: firstadmin
      CONSOLE_INITIAL_ADMIN_PASSWORD_FILE: /run/secrets/console_admin
    secrets: [console_db, console_admin]
secrets:
  console_admin: { file: "$work/secrets/console_admin" }
YAML
up down -v >/dev/null 2>&1
up up -d --wait >/dev/null
wait_ready http://127.0.0.1:18080 || fail "the console is not ready"
location=$(curl -s -o /dev/null -w '%{redirect_url}' http://127.0.0.1:18080/login)
[ -z "$location" ] || fail "/login should be the login page, got a redirect to '$location'"
listed=$(up exec -T console radiusward-console admin list 2>/dev/null) || fail "admin tool in the container"
grep -Eq '^firstadmin +admin .*temporary password' <<<"$listed" || fail "firstadmin with a temporary password: $listed"
echo "ok: no setup mode, firstadmin made with a temporary password"

step "3. the single jar through its command"
./mvnw -q -Pdist package -DskipTests
mkdir -p "$work/dist" "$work/data"
tar xzf target/radiusward-console-*-dist.tar.gz -C "$work/dist" --strip-components 1
RADIUSWARD_CONSOLE_HOME="$work/dist" CONSOLE_DATA_DIR="$work/data" QUARKUS_HTTP_HOST=127.0.0.1 QUARKUS_HTTP_PORT=18081 \
    QUARKUS_DATASOURCE_JDBC_URL=jdbc:postgresql://127.0.0.1:15432/console QUARKUS_DATASOURCE_USERNAME=console \
    QUARKUS_DATASOURCE_PASSWORD_FILE="$work/secrets/console_db" \
    "$work/dist/bin/radiusward-console" > "$work/jar.log" 2>&1 &
jar_pid=$!
wait_ready http://127.0.0.1:18081 || { tail -20 "$work/jar.log"; fail "the jar is not ready"; }
QUARKUS_HTTP_PORT=18081 RADIUSWARD_CONSOLE_HOME="$work/dist" "$work/dist/bin/radiusward-console" health || fail "health command"
echo "ok: the jar runs on the same database"

printf '\nAll package checks passed.\n'
