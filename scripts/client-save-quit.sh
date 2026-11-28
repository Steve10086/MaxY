#!/usr/bin/env bash
# In-game save-and-quit check. Starts runClient on a copy of a test world; the command runner sends COMMAND
# and, once SUCCESS appears in chat, leaves the world (the save-and-quit being tested).
#
# Result (first line of the summary file):
#   PASS          the game exited by itself within EXIT_WAIT seconds after the result: the quit completed
#   EXIT_TIMEOUT  the game was still running EXIT_WAIT seconds after the result: the quit hung. Thread dumps of
#                 every JVM are written next to the summary file, and the game is then ended.
#   LOAD_FAILED   the world could not be opened (for example its lock is held by another game process)
#   NO_RESULT     no result within MAX_WAIT seconds
#   GRADLE_FAILED the Gradle run ended before the command finished
#
# Usage: scripts/client-save-quit.sh <summary file>
# Environment:
#   COMMAND       the maxy command to run (default: maxy viewtest 3000 3000 6)
#   SUCCESS       chat text that ends the command (default: VIEWTEST result=PASS)
#   FAILURE       chat text that fails the command (default: VIEWTEST result=FAIL)
#   WORLD         name of the test save (default: a new name); a copy of SOURCE is made unless REUSE=1
#   SOURCE        save under run/ to copy (default: maxy-entity-repro)
#   REUSE=1       use the existing save WORLD as it is (keeps its data: use it for a second phase)
#   EXIT_WAIT     seconds the game may run after the result (default: 150)
#   MAX_WAIT      seconds for the whole run (default: 1500)
#   JDK_BIN       the JDK 21 bin folder with jps and jstack (default: the Zulu 21 install used by this project)

set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO" || exit 9

SUMMARY="${1:?usage: client-save-quit.sh <summary file>}"
COMMAND="${COMMAND:-maxy viewtest 3000 3000 6}"
SUCCESS="${SUCCESS:-VIEWTEST result=PASS}"
FAILURE="${FAILURE:-VIEWTEST result=FAIL}"
SOURCE="${SOURCE:-maxy-entity-repro}"
EXIT_WAIT="${EXIT_WAIT:-150}"
MAX_WAIT="${MAX_WAIT:-1500}"
JDK_BIN="${JDK_BIN:-/c/Program Files/Java/zulu21.32.17-ca-jdk21.0.2-win_x64/bin}"
JPS="$JDK_BIN/jps.exe"
JSTACK="$JDK_BIN/jstack.exe"
WORLD="${WORLD:-maxy-sq-$(date +%H%M%S)}"
LOG="run/logs/save-quit-$WORLD-$(date +%H%M%S).log"

say() { echo "$*" > "$SUMMARY"; }

# Process ids of the game JVMs (the NeoForge dev launcher's main class), one per line.
game_pids() { "$JPS" -l 2>/dev/null | grep "net.neoforged.devlaunch.Main" | awk '{print $1}'; }
# All JVM ids except Gradle, IntelliJ and jps itself.
other_pids() { "$JPS" -l 2>/dev/null | grep -v -E "GradleDaemon|GradleWorkerMain|gradle-wrapper|Jps|idea" | awk '{print $1}'; }
alive() { powershell.exe -NoProfile -Command "if (Get-Process -Id $1 -ErrorAction SilentlyContinue) { 'yes' } else { 'no' }" 2>/dev/null | tr -d '\r' | grep -q yes; }
stop_pid() { powershell.exe -NoProfile -Command "Stop-Process -Id $1 -Force -ErrorAction SilentlyContinue" >/dev/null 2>&1; }

if [ -z "${REUSE:-}" ]; then
  rm -rf "run/saves/$WORLD" || { say "LOAD_FAILED: could not remove the old copy run/saves/$WORLD (locked?)"; exit 1; }
  cp -r "run/$SOURCE" "run/saves/$WORLD" || { say "LOAD_FAILED: could not copy run/$SOURCE"; exit 1; }
fi

BEFORE="$(game_pids | tr '\n' ' ')"
./gradlew.bat runClient --console=plain "-PmaxyCommandWorld=$WORLD" "-PmaxyCommand=$COMMAND" \
  "-PmaxyCommandSuccess=$SUCCESS" "-PmaxyCommandFailure=$FAILURE" -PmaxyCommandTimeoutTicks=2400 ${MAXY_GRADLE_EXTRA:-} > "$LOG" 2>&1 &
GRADLE=$!

GAME=""
state=""
start=$(date +%s)
while :; do
  if [ -z "$GAME" ]; then
    for pid in $(game_pids); do
      case " $BEFORE " in *" $pid "*) ;; *) GAME="$pid" ;; esac
    done
  fi
  if grep -q "Failed to read level" "$LOG" 2>/dev/null; then state=LOAD_FAILED; break; fi
  if grep -q "\[MaxYCommand\] RESULT" "$LOG" 2>/dev/null; then state=RESULT; break; fi
  if ! kill -0 "$GRADLE" 2>/dev/null; then state=GRADLE_FAILED; break; fi
  if [ $(( $(date +%s) - start )) -gt "$MAX_WAIT" ]; then state=NO_RESULT; break; fi
  sleep 3
done

RESULT_LINE=$(grep -m1 "\[MaxYCommand\] RESULT" "$LOG" 2>/dev/null | tr -d '\r')
case "$state" in
  RESULT)
    rs=$(date +%s)
    exited=no
    while [ $(( $(date +%s) - rs )) -le "$EXIT_WAIT" ]; do
      if [ -z "$GAME" ]; then
        if ! kill -0 "$GRADLE" 2>/dev/null; then exited=yes; break; fi
      elif ! alive "$GAME"; then
        exited=yes; break
      fi
      sleep 2
    done
    if [ "$exited" = yes ]; then
      if echo "$RESULT_LINE" | grep -q "status=FAIL"; then
        say "FAIL: the command failed (the game still exited $(( $(date +%s) - rs )) s after the result, log $LOG). $RESULT_LINE"
      else
        say "PASS: the command passed and the game exited $(( $(date +%s) - rs )) s after the result (log $LOG). $RESULT_LINE"
      fi
    else
      for pid in $(other_pids); do "$JSTACK" "$pid" > "$SUMMARY.jstack-$pid.txt" 2>&1; done
      stop_pid "$GAME"
      say "EXIT_TIMEOUT: the game was still running $EXIT_WAIT s after the result (dumps: $SUMMARY.jstack-*.txt, log $LOG). $RESULT_LINE"
    fi
    ;;
  LOAD_FAILED)
    [ -n "$GAME" ] && stop_pid "$GAME"
    say "LOAD_FAILED: the world $WORLD could not be opened (log $LOG)"
    ;;
  GRADLE_FAILED)
    say "GRADLE_FAILED: the Gradle run ended before the command finished (log $LOG)"
    ;;
  NO_RESULT)
    if [ -n "$GAME" ] && alive "$GAME"; then
      for pid in $(other_pids); do "$JSTACK" "$pid" > "$SUMMARY.jstack-$pid.txt" 2>&1; done
      stop_pid "$GAME"
    fi
    say "NO_RESULT within $MAX_WAIT s (log $LOG)"
    ;;
esac

# Leave nothing running from this run: the game is ended above when it still runs.
[ -n "$GAME" ] && alive "$GAME" && stop_pid "$GAME"
echo "done" >> "$SUMMARY"
