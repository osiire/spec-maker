#!/usr/bin/env bash
# Builds the browser view, runs the tests and packages target/scala-*/spec-maker.jar.
set -euo pipefail
cd "$(dirname "$0")"
[ -f .tools/env.sh ] && . .tools/env.sh
(cd web && npm ci --no-fund && npm run build)
sbt -batch test assembly
