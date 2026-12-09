#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Runs ./gradlew with the given arguments. If it fails while fetching a dependency or plugin from a repository (a
# transient network or server error, as in B6's intermittent kotlin-gradle-plugin resolution, or a plugin marker that
# Gradle reports as "could not resolve plugin artifact", 9 Dec 2026), it retries up to two
# more times, with --info so the log shows the repository's actual HTTP or TLS error. Any other failure, including
# dependency verification, fails at once. Output goes to stdout and to $GRADLE_RETRY_LOG (default:
# $RUNNER_TEMP/gradle-retry.log); the last attempt's log is kept.
set -uo pipefail
log="${GRADLE_RETRY_LOG:-${RUNNER_TEMP:-/tmp}/gradle-retry.log}"
fetch='Could not (resolve|GET|HEAD|download)|could not resolve plugin artifact|Could not find org\.jetbrains\.kotlin:kotlin-gradle-plugin|Read timed out|Connect(ion)? (timed out|reset|refused)|Received status code 5[0-9][0-9]|Remote host terminated the handshake'
for attempt in 1 2 3; do
  extra=(); [[ $attempt -gt 1 ]] && extra=(--info)
  ./gradlew --stacktrace "${extra[@]}" "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  [[ $status -eq 0 ]] && exit 0
  if grep -q 'Dependency verification failed' "$log" || ! grep -Eq "$fetch" "$log"; then exit "$status"; fi
  [[ $attempt -eq 3 ]] && break
  echo "::warning::Gradle could not fetch a dependency (attempt $attempt of 3); retrying in $((attempt * 30)) s"
  sleep $((attempt * 30))
done
echo "::error::Gradle could not fetch a dependency after 3 attempts"
exit "$status"
