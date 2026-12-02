#!/usr/bin/env bash
# Dev: runs the client on a copy of a save, sends COMMAND (a|b|c: steps) and ends the game once its result line is in the log
# (or after DEADLINE seconds). A client whose world is still being saved 40 s after the result is killed: the probes
# here measure the client, not the quit.
#
# Usage: scripts/client-probe.sh <label>
# Environment: SOURCE (save under run/saves to copy), COMMAND, SUCCESS (regex of the chat line that ends it),
#   DELAY (ticks before the first command, default 900), STEP (ticks between commands, default 20), DEADLINE (seconds, 600)
set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO" || exit 9
LABEL="${1:?usage: client-probe.sh <label>}"
SOURCE="${SOURCE:?SOURCE save name}"
COMMAND="${COMMAND:-maxyclientsparse}"
SUCCESS="${SUCCESS:-MaxYClientSparse}"
DELAY="${DELAY:-900}"
STEP="${STEP:-20}"
DEADLINE="${DEADLINE:-600}"
JDK_BIN="${JDK_BIN:-/c/Program Files/Java/zulu21.32.17-ca-jdk21.0.2-win_x64/bin}"
LOG="run/logs/client-probe-$LABEL.log"
WORLD="probe-$LABEL"

rm -rf "run/saves/$WORLD" && cp -r "run/saves/$SOURCE" "run/saves/$WORLD" || exit 1
./gradlew.bat runClient --console=plain "-PmaxyCommandWorld=$WORLD" "-PmaxyCommand=$COMMAND" \
  "-PmaxyCommandSuccess=$SUCCESS" "-PmaxyCommandDelayTicks=$DELAY" "-PmaxyCommandStepTicks=$STEP" \
  -PmaxyCommandTimeoutTicks=2400 > "$LOG" 2>&1 &
GRADLE=$!
start=$(date +%s)
result=""
while [ $(( $(date +%s) - start )) -lt "$DEADLINE" ]; do
  if grep -q "MaxYCommand\] RESULT" "$LOG" 2>/dev/null; then result=$(grep "MaxYCommand\] RESULT" "$LOG" | head -1); break; fi
  kill -0 $GRADLE 2>/dev/null || break
  sleep 5
done
if [ -n "$result" ]; then
  for _ in 1 2 3 4 5 6 7 8; do
    "$JDK_BIN/jps.exe" -l | grep -q devlaunch || break
    sleep 5
  done
fi
for pid in $("$JDK_BIN/jps.exe" -l | grep devlaunch | awk '{print $1}'); do
  powershell.exe -NoProfile -Command "Stop-Process -Id $pid -Force" >/dev/null 2>&1
  echo "killed game $pid (still running)"
done
kill $GRADLE 2>/dev/null
echo "${result:-NO_RESULT}"
