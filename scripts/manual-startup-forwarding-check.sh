#!/usr/bin/env bash
# Manual startup forwarding check, automated as far as a script can go.
#
# Starts the real app once, then starts a second process with a FHIR file and a third
# process with a launch link while the first window is still starting. Checks that both
# late processes exit with code 0, that the app accepted the file first and the link
# second, and that the first process is still the only one running.
#
# The app runs against a temporary home directory, so the user's settings and recovery
# snapshots are not touched. Prerequisites:
#   - build first: ./mvnw -q -DskipTests package   (creates target/classes and target/lib)
#   - "Allow multiple windows" must be off in the running preferences
#
# Visual confirmation (one window, the launch workbench on top) still needs a person.

set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

if [ ! -f target/classes/com/spiraleyes/fhirviewer/Launcher.class ] || [ ! -d target/lib ]; then
    echo "Build first: ./mvnw -q -DskipTests package"
    exit 2
fi

if ! command -v java >/dev/null 2>&1; then
    echo "java was not found on PATH"
    exit 2
fi

case "$(uname -s 2>/dev/null || echo unknown)" in
    MINGW*|MSYS*|CYGWIN*) SEP=";" ;;
    *) SEP=":" ;;
esac
CP="target/classes${SEP}target/lib/*"

WORK="$(mktemp -d)"
PIDS=""
cleanup() {
    for pid in $PIDS; do
        kill "$pid" 2>/dev/null || true
    done
    sleep 0.3
    for pid in $PIDS; do
        kill -9 "$pid" 2>/dev/null || true
    done
    rm -rf "$WORK"
}
trap cleanup EXIT

APP_LOG="$WORK/app.log"
FILE="$ROOT/src/main/resources/samples/patient-example.json"
LINK="fhirviewer://launch?iss=https%3A%2F%2Fehr.example.com%2Ffhir&launch=manual-check"

HOME_ARG="$WORK"
FILE_ARG="$FILE"
case "$SEP" in
    ";")
        HOME_ARG="$(cygpath -m "$WORK")"
        FILE_ARG="$(cygpath -m "$FILE")"
        ;;
esac

java -Duser.home="$HOME_ARG" -Dfhirviewer.recovery.home="$HOME_ARG" \
    -cp "$CP" com.spiraleyes.fhirviewer.Launcher >"$APP_LOG" 2>&1 &
APP_PID=$!
PIDS="$PIDS $APP_PID"

# Wait until the first process owns the listener (its instance file is written before
# the window build), then start the second and third processes during that build.
for _ in $(seq 1 200); do
    if [ -f "$WORK/.fhirviewer/instance" ]; then
        break
    fi
    sleep 0.1
done
if [ ! -f "$WORK/.fhirviewer/instance" ]; then
    echo "FAIL: the first app did not publish its listener within 20 seconds"
    echo "--- app log ---"
    tail -40 "$APP_LOG"
    exit 1
fi
java -Duser.home="$HOME_ARG" -Dfhirviewer.recovery.home="$HOME_ARG" \
    -cp "$CP" com.spiraleyes.fhirviewer.Launcher "$FILE_ARG" >"$WORK/file.log" 2>&1 &
FILE_PID=$!
PIDS="$PIDS $FILE_PID"
sleep 0.4
java -Duser.home="$HOME_ARG" -Dfhirviewer.recovery.home="$HOME_ARG" \
    -cp "$CP" com.spiraleyes.fhirviewer.Launcher "$LINK" >"$WORK/link.log" 2>&1 &
LINK_PID=$!
PIDS="$PIDS $LINK_PID"

wait "$FILE_PID"; FILE_EXIT=$?
wait "$LINK_PID"; LINK_EXIT=$?

FILE_LINE=""
LINK_LINE=""
for _ in $(seq 1 100); do
    FILE_LINE="$(grep -n "Accepted a forwarded FILE request" "$APP_LOG" | head -1 | cut -d: -f1)"
    LINK_LINE="$(grep -n "Accepted a forwarded LAUNCH request" "$APP_LOG" | head -1 | cut -d: -f1)"
    if [ -n "$FILE_LINE" ] && [ -n "$LINK_LINE" ]; then
        break
    fi
    sleep 0.15
done

READY_LINE=""
for _ in $(seq 1 400); do
    READY_LINE="$(grep -n "Window ready in" "$APP_LOG" | tail -1 | cut -d: -f1)"
    if [ -n "$READY_LINE" ]; then
        break
    fi
    sleep 0.1
done

OPENED_FILE=""
OPENED_LINK=""
for _ in $(seq 1 100); do
    OPENED_FILE="$(grep -n "Forwarded FILE request opened" "$APP_LOG" | head -1 | cut -d: -f1)"
    # The launch workbench opens with a modal wait, so its "opened" log comes only after
    # it closes. Discovery is logged as the link is applied inside the workbench.
    OPENED_LINK="$(grep -n "Discovering SMART configuration" "$APP_LOG" | head -1 | cut -d: -f1)"
    if [ -n "$OPENED_FILE" ] && [ -n "$OPENED_LINK" ]; then
        break
    fi
    sleep 0.1
done

FAIL=0
if [ "$FILE_EXIT" -ne 0 ]; then
    echo "FAIL: the file process exited with $FILE_EXIT"
    FAIL=1
fi
if [ "$LINK_EXIT" -ne 0 ]; then
    echo "FAIL: the launch link process exited with $LINK_EXIT"
    FAIL=1
fi
if [ -z "$FILE_LINE" ] || [ -z "$LINK_LINE" ]; then
    echo "FAIL: the app did not accept both forwarded requests"
    FAIL=1
elif [ "$FILE_LINE" -gt "$LINK_LINE" ]; then
    echo "FAIL: the launch link was accepted before the file"
    FAIL=1
fi
if [ -z "$READY_LINE" ]; then
    echo "FAIL: the first window did not finish building"
    FAIL=1
fi
if [ -z "$OPENED_FILE" ] || [ -z "$OPENED_LINK" ]; then
    echo "FAIL: the window did not open both forwarded requests"
    FAIL=1
fi
if ! kill -0 "$APP_PID" 2>/dev/null; then
    echo "FAIL: the first app process ended during the check"
    FAIL=1
fi

if [ "$FAIL" -eq 0 ]; then
    echo "PASS: one app accepted the file (line $FILE_LINE) then the launch link (line $LINK_LINE)."
    echo "The window opened the file and the SMART Launch Workbench after it became ready."
    grep "Window ready in" "$APP_LOG" | tail -1
    echo "The app log is kept only during the run; the window closes when the script exits."
else
    echo "--- app log ---"
    tail -40 "$APP_LOG"
fi
exit "$FAIL"
