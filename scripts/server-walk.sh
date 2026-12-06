#!/usr/bin/env bash
# One height-curve walk on a dedicated server (no client: the client's chunks are dense arrays by design and would hide
# what the server does). Builds run/server-<label> from run/saves/Abyss H<height> (python scripts/make-height-world.py first),
# starts runServer with -Dmaxy.serverCommand (ServerAutoCommand runs the walk and stops the server), and takes
# GC.class_histogram snapshots of the server JVM every STEP seconds: run/heap/<label>-<start|tN>.txt.
# Usage: scripts/server-walk.sh <label> <height>   (the walk: 60 s walking, 120 s idle, 120 s release)
set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO" || exit 9
LABEL="${1:?label}"
HEIGHT="${2:?height}"
STEP="${STEP:-60}"
TOTAL="${TOTAL:-300}"
JDK="/c/Program Files/Java/zulu21.32.17-ca-jdk21.0.2-win_x64/bin"
DIR="run/server-$LABEL"
OUT="$REPO/run/heap"
LOG="$REPO/run/logs/save-quit-heap-$LABEL-$(date +%H%M%S).log"
mkdir -p "$OUT" "$REPO/run/logs"

if [ -z "${REUSE:-}" ]; then   # REUSE=1: start again on the world the last run of this label left (restart tests)
    rm -rf "$DIR" && mkdir -p "$DIR/config" "$DIR/world"
    cp -r "run/saves/${SAVE:-Abyss H$HEIGHT}/." "$DIR/world/"
fi
mkdir -p "$DIR/config" "$DIR/world"
cp run/config/*.toml "$DIR/config/" 2>/dev/null
if [ -n "${MODS:-}" ]; then mkdir -p "$DIR/mods"; cp $MODS "$DIR/mods/"; fi   # MODS: jars to run with (a space-separated list of paths)
if [ -n "${CONFIGS:-}" ]; then cp $CONFIGS "$DIR/config/"; fi   # CONFIGS: extra config files (space-separated paths)
printf '#MaxY view rings in chunks\nfar=14\nouter=8\n' > "$DIR/config/maxy-view-rings.properties"
echo "eula=true" > "$DIR/eula.txt"
{ grep -v "^level-name\|^view-distance\|^online-mode\|^spawn-protection" run/server.properties; echo "level-name=world"; echo "view-distance=14"; echo "online-mode=false"; echo "spawn-protection=0"; echo "max-tick-time=-1"; } > "$DIR/server.properties"

MAXY_WALK_RINGS="${MAXY_WALK_RINGS:-6,8,14}" ./gradlew.bat runServer --console=plain "-PmaxyServerDir=$DIR" \
    "-PmaxyServerCommand=${CMD:-maxy viewwalk 760000 200000 6 16 60}" > "$LOG" 2>&1 &
RUNNER=$!
alive() { kill -0 "$RUNNER" 2>/dev/null; }

GAME=""
for _ in $(seq 1 120); do
    alive || break
    GAME=$("$JDK/jps.exe" -l 2>/dev/null | grep "net.neoforged.devlaunch.Main" | awk '{print $1}' | head -n 1)
    [ -n "$GAME" ] && break
    sleep 2
done
[ -z "$GAME" ] && { echo "no server process"; wait "$RUNNER"; exit 1; }

snapshot() {  # name pattern
    local waited=0
    until grep -q "$2" "$LOG" 2>/dev/null; do
        alive || return 1
        waited=$((waited + 1)); [ "$waited" -gt 240 ] && return 1
        sleep 1
    done
    for n in 1 2 3; do "$JDK/jstack.exe" "$GAME" > "$OUT/$LABEL-$1.stack$n" 2>&1; sleep 1; done
    { "$JDK/jcmd.exe" "$GAME" GC.heap_info; "$JDK/jcmd.exe" "$GAME" GC.class_histogram; } > "$OUT/$LABEL-$1.txt" 2>&1
}
if [ -n "${NOSNAP:-}" ]; then   # a one-shot command run (CMD): no walk to sample
    for ((waited = 0; waited < ${DEADLINE:-720}; waited += 2)); do alive || break; sleep 2; done
    alive && { taskkill //PID "$GAME" //F //T > /dev/null 2>&1; taskkill //PID "$RUNNER" //F //T > /dev/null 2>&1; }
    echo "server run $LABEL ($HEIGHT) ended; log $LOG"; exit 0
fi
snapshot start "VIEWTEST walk start"
# Server-thread samples while the walker walks (SAMPLES x 2 s): where its time goes, by frame, in run/heap/<label>-walk.stacks.
for ((i = 0; i < ${SAMPLES:-25}; i++)); do
    alive || break
    "$JDK/jstack.exe" "$GAME" 2>/dev/null | awk '/^"Server thread"/{p=1} p{print} /^$/{if(p){exit}}' >> "$OUT/$LABEL-walk.stacks"
    echo "=====" >> "$OUT/$LABEL-walk.stacks"
    sleep 1
done
for ((t = STEP; t < TOTAL; t += STEP)); do snapshot "t$t" "VIEWWALK t=${t}s " || true; done
# Never unbounded: past DEADLINE seconds (the walk is 300 s plus startup) the server and its launcher are killed.
DEADLINE="${DEADLINE:-720}"
for ((waited = 0; waited < DEADLINE; waited += 2)); do alive || break; sleep 2; done
if alive; then
    echo "deadline $DEADLINE s passed: killing the server" >&2
    taskkill //PID "$GAME" //F //T > /dev/null 2>&1
    taskkill //PID "$RUNNER" //F //T > /dev/null 2>&1
fi
echo "server run $LABEL ($HEIGHT) ended; log $LOG"
