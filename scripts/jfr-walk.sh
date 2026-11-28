#!/usr/bin/env bash
# Runs one walk through client-save-quit.sh and records the game JVM with JFR (profile settings) from the start of the
# game until the walk reports VIEWTEST done. Usage: scripts/jfr-walk.sh <label> <command> [extra gradle args]
# Output: run/jfr/<label>.jfr and the summary of the save-quit run next to it.
set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO" || exit 9
LABEL="${1:?label}"
CMD="${2:?command}"
EXTRA="${3:-}"
JDK="/c/Program Files/Java/zulu21.32.17-ca-jdk21.0.2-win_x64/bin"
WORLD="jfr-$LABEL"
OUT="$REPO/run/jfr"
mkdir -p "$OUT"
SUMMARY="$OUT/$LABEL-summary.txt"

MAXY_GRADLE_EXTRA="$EXTRA" COMMAND="$CMD" WORLD="$WORLD" SOURCE="saves/New World" SUCCESS="VIEWTEST done" \
    bash scripts/client-save-quit.sh "$SUMMARY" &
RUNNER=$!

GAME=""
for _ in $(seq 1 300); do
    GAME=$("$JDK/jps.exe" -l 2>/dev/null | grep "net.neoforged.devlaunch.Main" | awk '{print $1}' | head -n 1)
    [ -n "$GAME" ] && break
    sleep 2
done
if [ -z "$GAME" ]; then
    echo "no game process found" >&2
    wait "$RUNNER"
    exit 1
fi

WIN_FILE="$(cygpath -w "$OUT/$LABEL.jfr")"
"$JDK/jcmd.exe" "$GAME" JFR.start name=walk settings=profile >/dev/null

LOG=""
for _ in $(seq 1 300); do
    LOG=$(ls -t "$REPO"/run/logs/save-quit-"$WORLD"-*.log 2>/dev/null | head -n 1)
    if [ -n "$LOG" ] && grep -q "VIEWTEST done" "$LOG" 2>/dev/null; then
        break
    fi
    sleep 2
done
"$JDK/jcmd.exe" "$GAME" JFR.dump name=walk filename="$WIN_FILE" >/dev/null
wait "$RUNNER"
echo "recording: $OUT/$LABEL.jfr"
echo "log: $LOG"
