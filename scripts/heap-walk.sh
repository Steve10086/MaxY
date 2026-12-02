#!/usr/bin/env bash
# Runs one walk through client-save-quit.sh and takes heap snapshots of the game JVM when the walk starts, every
# STEP seconds of the walk (default 20) and when it is done: GC.class_histogram (live objects, after a full GC, which
# pauses the game for about a second) and GC.heap_info.
# Usage: scripts/heap-walk.sh <label> <command> <walk seconds>. Environment variables pass through to the game (MAXY_*).
# Output: run/heap/<label>-<start|tN|done>.txt and the summary of the save-quit run next to them.
#
# Exit guards (each wait ends at the first of these):
#   - the save-quit run has ended (its process is gone): no further log line can come, so the snapshot is skipped;
#   - the snapshot's log line appeared;
#   - SNAPSHOT_WAIT seconds passed for that snapshot (default 90);
#   - the whole script is past the walk length plus OVERALL_SLACK seconds (default 600): it stops waiting.
set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO" || exit 9
LABEL="${1:?label}"
CMD="${2:?command}"
SECONDS_TOTAL="${3:?walk seconds}"
STEP="${STEP:-20}"
SNAPSHOT_WAIT="${SNAPSHOT_WAIT:-90}"
OVERALL_SLACK="${OVERALL_SLACK:-600}"
JDK="/c/Program Files/Java/zulu21.32.17-ca-jdk21.0.2-win_x64/bin"
WORLD="heap-$LABEL"
OUT="$REPO/run/heap"
mkdir -p "$OUT"
START_EPOCH=$(date +%s)
DEADLINE=$((START_EPOCH + SECONDS_TOTAL + OVERALL_SLACK + 120))

COMMAND="$CMD" WORLD="$WORLD" SOURCE="${SOURCE:-saves/New World}" SUCCESS="VIEWTEST done" \
    bash scripts/client-save-quit.sh "$OUT/$LABEL-summary.txt" &
RUNNER=$!

run_alive() {
    kill -0 "$RUNNER" 2>/dev/null
}

GAME=""
while [ "$(date +%s)" -lt "$DEADLINE" ] && run_alive; do
    GAME=$("$JDK/jps.exe" -l 2>/dev/null | grep "net.neoforged.devlaunch.Main" | awk '{print $1}' | head -n 1)
    [ -n "$GAME" ] && break
    sleep 2
done
if [ -z "$GAME" ]; then
    echo "no game process found (or the run ended first)" >&2
    wait "$RUNNER"
    exit 1
fi

# snapshot <name> <log pattern>: waits for the pattern in the run's log (bounded, see the header), then records the heap.
snapshot() {
    local log="" waited=0
    while :; do
        log=$(ls -t "$REPO"/run/logs/save-quit-"$WORLD"-*.log 2>/dev/null | head -n 1)
        if [ -n "$log" ] && grep -q "$2" "$log" 2>/dev/null; then
            break
        fi
        if ! run_alive; then
            echo "snapshot $1 skipped: the run ended before '$2'" >&2
            return 1
        fi
        if [ "$waited" -ge "$SNAPSHOT_WAIT" ] || [ "$(date +%s)" -ge "$DEADLINE" ]; then
            echo "snapshot $1 skipped: '$2' not seen after ${waited}s" >&2
            return 1
        fi
        sleep 1
        waited=$((waited + 1))
    done
    {
        "$JDK/jcmd.exe" "$GAME" GC.heap_info
        "$JDK/jcmd.exe" "$GAME" GC.class_histogram
    } > "$OUT/$LABEL-$1.txt" 2>&1
}
snapshot start "VIEWTEST walk start"
for ((t = STEP; t < SECONDS_TOTAL; t += STEP)); do
    snapshot "t$t" "VIEWWALK t=${t}s " || true
done
snapshot done "VIEWTEST done" || true
wait "$RUNNER"
echo "snapshots: $OUT/$LABEL-*.txt"
