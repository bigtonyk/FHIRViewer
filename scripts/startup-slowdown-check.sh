#!/usr/bin/env bash
# Startup slowdown check.
#
# Starts the real app once with a normal start (no file argument, empty temporary
# home), reads the permanent phase timings from the log, and warns when a phase or
# the total startup is much slower than the baseline in
# scripts/startup-baseline.properties.
#
# "Much slower" means: more than baseline * 1.5 + 300 ms. Override the factors with
# STARTUP_SLOW_FACTOR and STARTUP_SLOW_SLACK_MS if needed.
#
# Prerequisites:
#   - build first: ./mvnw -q -DskipTests package   (creates target/classes and target/lib)
#   - a desktop session (JavaFX needs a display)
#
# Exit codes: 0 no slowdown, 1 a phase is much slower, 2 the check could not run.

set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 2

FACTOR="${STARTUP_SLOW_FACTOR:-1.5}"
SLACK_MS="${STARTUP_SLOW_SLACK_MS:-300}"
BASELINE="${STARTUP_BASELINE:-$ROOT/scripts/startup-baseline.properties}"

if [ ! -f target/classes/com/spiraleyes/fhirviewer/Launcher.class ] || [ ! -d target/lib ]; then
    echo "Build first: ./mvnw -q -DskipTests package"
    exit 2
fi

if ! command -v java >/dev/null 2>&1; then
    echo "java was not found on PATH"
    exit 2
fi

if [ ! -f "$BASELINE" ]; then
    echo "Baseline file not found: $BASELINE"
    exit 2
fi

case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) SEP=";" ;;
    *) SEP=":" ;;
esac
CP="target/classes${SEP}target/lib/*"

WORK="$(mktemp -d)"
APP_PID=""
cleanup() {
    if [ -n "$APP_PID" ]; then
        kill "$APP_PID" 2>/dev/null || true
        sleep 0.3
        kill -9 "$APP_PID" 2>/dev/null || true
    fi
    rm -rf "$WORK"
}
trap cleanup EXIT

HOME_ARG="$WORK"
case "$SEP" in
    ";")
        HOME_ARG="$(cygpath -m "$WORK")"
        ;;
esac

APP_LOG="$WORK/app.log"
java -Duser.home="$HOME_ARG" -Dfhirviewer.recovery.home="$HOME_ARG" \
    -cp "$CP" com.spiraleyes.fhirviewer.Launcher >"$APP_LOG" 2>&1 &
APP_PID=$!

for _ in $(seq 1 450); do
    if grep -q "Window ready in" "$APP_LOG" && grep -q "Startup phases:" "$APP_LOG"; then
        break
    fi
    sleep 0.1
done

READY_LINE="$(grep "Window ready in" "$APP_LOG" | tail -1)"
PHASE_LINE="$(grep "Startup phases:" "$APP_LOG" | tail -1)"
if [ -z "$READY_LINE" ] || [ -z "$PHASE_LINE" ]; then
    echo "FAIL: the app did not log its startup timings within 45 seconds"
    echo "--- app log ---"
    tail -40 "$APP_LOG"
    exit 2
fi

READY_MS="$(printf '%s\n' "$READY_LINE" | sed -n 's/.*Window ready in \([0-9][0-9]*\) ms.*/\1/p')"
ENGINE_MS="$(printf '%s\n' "$PHASE_LINE" | sed -n 's/.*engine \([0-9][0-9]*\) ms.*/\1/p')"
TREE_MS="$(printf '%s\n' "$PHASE_LINE" | sed -n 's/.*tree \([0-9][0-9]*\) ms.*/\1/p')"
STYLING_MS="$(printf '%s\n' "$PHASE_LINE" | sed -n 's/.*styling \([0-9][0-9]*\) ms.*/\1/p')"
LAYOUT_MS="$(printf '%s\n' "$PHASE_LINE" | sed -n 's/.*layout \([0-9][0-9]*\) ms.*/\1/p')"
SHOW_MS="$(printf '%s\n' "$PHASE_LINE" | sed -n 's/.*first show \([0-9][0-9]*\) ms.*/\1/p')"

baseline() {
    grep -E "^$1=" "$BASELINE" | tail -1 | cut -d= -f2 | tr -d '[:space:]'
}

WARNED=0
check() {
    name="$1"
    actual="$2"
    key="$3"
    base="$(baseline "$key")"
    if ! printf '%s' "$actual" | grep -qE '^[0-9]+$'; then
        echo "FAIL: could not read the $name time from the startup log"
        exit 2
    fi
    if ! printf '%s' "$base" | grep -qE '^[0-9]+$'; then
        echo "FAIL: baseline value '$key' is missing or not a number in $BASELINE"
        exit 2
    fi
    limit="$(awk -v b="$base" -v f="$FACTOR" -v s="$SLACK_MS" \
        'BEGIN { printf "%.0f", b * f + s }')"
    printf '%-10s %6s ms  (baseline %s ms, warn over %s ms)  ' \
        "$name" "$actual" "$base" "$limit"
    if [ "$actual" -gt "$limit" ]; then
        echo "WARN: much slower than baseline"
        WARNED=1
    else
        echo "ok"
    fi
}

echo "Startup log:"
echo "  $READY_LINE"
echo "  $PHASE_LINE"
echo
check "engine" "$ENGINE_MS" "engine"
check "tree" "$TREE_MS" "tree"
check "styling" "$STYLING_MS" "styling"
check "layout" "$LAYOUT_MS" "layout"
check "first show" "$SHOW_MS" "firstShow"
check "total" "$READY_MS" "ready"

if [ "$WARNED" -ne 0 ]; then
    echo
    echo "WARN: startup is much slower than the baseline in $BASELINE."
    exit 1
fi

echo
echo "PASS: startup is within the expected range."
exit 0
