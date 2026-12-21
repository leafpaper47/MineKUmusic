#!/usr/bin/env bash
# Run one Gradle build, retrying up to three times only for transient
# repository/network failures (for example Maven Central HTTP 429).
# Usage: run-gradle.sh <label> <command> [args...]
set -u
label="$1"
shift
log="${RUNNER_TEMP:-/tmp}/gradle-${label}.log"

for attempt in 1 2 3; do
  echo "Running Gradle (${label}), attempt ${attempt} of 3..."
  set +e
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  set -e
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$attempt" -lt 3 ] && grep -Eiq 'status code 429|Too Many Requests|status code 50[234]|Read timed out|Connection reset|Could not connect|Remote host terminated' "$log"; then
    delay=$((attempt * 20))
    echo "::warning::Gradle (${label}) attempt ${attempt} hit a transient network/repository error; retrying in ${delay}s."
    sleep "$delay"
  else
    exit "$status"
  fi
done
