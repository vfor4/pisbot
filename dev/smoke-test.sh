#!/usr/bin/env bash
# Runs the packaged app against dev/fake_server.py. Exits with 1 if a check fails.
set -u
cd "$(dirname "$0")/.."

FAKE=http://127.0.0.1:9911
APP=http://127.0.0.1:8080
WORK=$(mktemp -d)
app_pid= fake_pid= failed=0

stop() { [ -n "$1" ] && kill "$1" 2>/dev/null && wait "$1" 2>/dev/null; }
trap 'stop "$app_pid"; stop "$fake_pid"; rm -rf "$WORK"' EXIT

check() { # name, expected text, actual text
    if [[ "$3" == *"$2"* ]]; then echo "ok    $1"
    else echo "FAIL  $1: expected '$2', got '$3'"; failed=1; fi
}
message() {
    curl -s -m 20 -w ' HTTP %{http_code}' "$APP/v1/messages" -H 'Content-Type: application/json' \
        -H 'x-api-key: caller-key' -d "${1:-{\"system\":\"Be nice\",\"messages\":[]\}}"
}
fake() { curl -s "$FAKE/$1"; }
start_app() {
    : > "$WORK/app.log"
    PATH="$WORK/bin:$PATH" java -jar target/pisbot-0.0.1-SNAPSHOT.jar \
        --claude.upstream-url="$FAKE" \
        --oauth.authorization-uri="$FAKE/authorize" \
        --oauth.token-uri="$FAKE/token" \
        --oauth.client-id=fake --oauth.client-secret= \
        --oauth.redirect-uri=http://localhost:54549/callback \
        --oauth.token-file="$WORK/token.json" >> "$WORK/app.log" 2>&1 &
    app_pid=$!
    for _ in $(seq 60); do
        grep -q "Started PisbotApplication" "$WORK/app.log" && return
        kill -0 "$app_pid" 2>/dev/null || break
        sleep 0.5
    done
    echo "PisBot did not start:"; tail -20 "$WORK/app.log"; exit 1
}

./mvnw -q -DskipTests package || exit 1

# Stands in for the browser that PisBot opens at startup.
mkdir "$WORK/bin"
for name in xdg-open open; do
    printf '#!/bin/sh\ncurl -sL "$1" > "%s/browser.txt"\n' "$WORK" > "$WORK/bin/$name"
    chmod +x "$WORK/bin/$name"
done

python3 dev/fake_server.py > /dev/null 2>&1 &
fake_pid=$!
start_app
for _ in $(seq 20); do [ -s "$WORK/browser.txt" ] && break; sleep 0.5; done

check "logs in at startup" "Logged in" "$(cat "$WORK/browser.txt" 2>/dev/null)"
check "forwards a message" "HTTP 200" "$(message)"
check "streams" "data: 3" "$(message '{"stream":true}')"
check "passes on an invalid system list" "HTTP 400" "$(message '{"system":["text"]}')"
check "counts tokens" '"input_tokens": 42' "$(curl -s "$APP/v1/messages/count_tokens" \
    -H 'Content-Type: application/json' -d '{"messages":[]}')"
check "lists models" '"data": [{' "$(curl -s "$APP/v1/models")"
check "gets one model" '"id": "fake-model"' "$(curl -s "$APP/v1/models/fake-model")"
check "passes on an unknown model" "not_found_error" "$(curl -s "$APP/v1/models/nope")"

fake revoke > /dev/null
message > "$WORK/1" & one=$!
message > "$WORK/2" & two=$!
wait $one $two
check "replaces a rejected token (1)" "HTTP 200" "$(cat "$WORK/1")"
check "replaces a rejected token (2)" "HTTP 200" "$(cat "$WORK/2")"
check "refreshes only once" '"token_calls": 2}' "$(fake stats)"

fake revoke > /dev/null
check "replaces a rejected token for models" '"data": [{' "$(curl -s "$APP/v1/models")"
fake revoke > /dev/null
check "replaces a rejected token for token counts" '"input_tokens": 42' "$(curl -s \
    "$APP/v1/messages/count_tokens" -H 'Content-Type: application/json' -d '{"messages":[]}')"

stop "$app_pid"; start_app
check "keeps the login after a restart" "HTTP 200" "$(message)"

fake revoke > /dev/null; fake 'config?token_down=1' > /dev/null
check "reports a broken token endpoint" "HTTP 502" "$(message)"
fake 'config?token_down=0' > /dev/null
check "recovers when it is back" "HTTP 200" "$(message)"

fake 'revoke?all=1' > /dev/null
check "asks for a new login" "HTTP 401" "$(message)"
check "logs in again" "Logged in" "$(curl -sL "$APP/oauth/login")"
check "works after the new login" "HTTP 200" "$(message)"

fake 'config?drop=1' > /dev/null
check "reports a cut-off stream" "event: error" "$(message '{"stream":true}')"
stop "$fake_pid"; fake_pid=
check "reports upstream down" "HTTP 502" "$(message)"

[ $failed = 0 ] && echo "All checks passed"
exit $failed
