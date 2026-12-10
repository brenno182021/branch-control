#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
java_cmd="${BRANCH_CONTROL_JAVA_HOME:-${JAVA_HOME:-}}"
java_cmd="${java_cmd:+$java_cmd/bin/}java"
mkdir -p data/tmp
build_status=0
node frontend/scripts/build-required.mjs || build_status=$?
if [[ "$build_status" -eq 10 ]]; then
  echo 'Aplicação ausente ou desatualizada. Compilando o projeto...'
  bash ./compilar.sh
elif [[ "$build_status" -ne 0 ]]; then
  exit "$build_status"
fi
exec "$java_cmd" -Dfile.encoding=UTF-8 -jar backend/target/branch-control.jar
