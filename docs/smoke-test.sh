#!/bin/sh
# Starts BookWatch with docker compose from a clean folder, uses it for real, then checks that a backup can be restored.
# Needs docker, curl and jq. Run it from the project folder: sh docs/smoke-test.sh
set -eu
root=$(pwd); work=$(mktemp -d); export DATA_PATH="$work/data" INBOX_PATH="$work/inbox" DB_PASSWORD=smoke-test SETUP_CODE=SMOKE123 PORT=18080 SERVER_URL=http://localhost:18080 TZ=UTC
dc() { docker compose -p bookwatch-smoke -f "$root/docker-compose.yml" --env-file /dev/null "$@"; }
finish() { s=$?; [ $s = 0 ] || dc logs --tail 80; dc down -v >/dev/null 2>&1; docker run --rm -v "$work:/w" alpine sh -c 'rm -rf /w/*' >/dev/null 2>&1; rmdir "$work"; exit $s; }
trap finish EXIT
api=http://localhost:$PORT/api/v1
post() { curl -fsS -H 'Content-Type: application/json' ${token:+-H "Authorization: Bearer $token"} -d "$2" "$api$1"; }
sql() { dc exec -T db psql -U bookwatch -d bookwatch -tAc "$1"; }
wait_up() { for i in $(seq 60); do curl -fsS "$api/health" >/dev/null 2>&1 && return; sleep 1; done; echo "The server didn't start"; exit 1; }

mkdir -p "$INBOX_PATH"
dc up -d
wait_up
token=$(post /setup '{"code":"SMOKE123","username":"olive","password":"correct horse battery","name":"Olive"}' | jq -r .token)
company=$(cat /proc/sys/kernel/random/uuid); member=$(cat /proc/sys/kernel/random/uuid)
post /companies "{\"id\":\"$company\",\"memberId\":\"$member\",\"name\":\"Smoke Test\"}" >/dev/null
curl -fsS "http://localhost:$PORT/" | grep -q BookWatch
dc logs bookwatch | grep -q "Open BookWatch in a browser at http://localhost:$PORT"
curl -fsS -H "Authorization: Bearer $token" "$api/updates" | jq -e '.versions[0].version == .version' >/dev/null
echo "ok: setup, company, web page and changelog"

# With the wrong password the log has to say so. That takes a minute, so it runs beside the rest.
(timeout 150 docker compose -p bookwatch-smoke -f "$root/docker-compose.yml" --env-file /dev/null run --rm --no-deps -T -e DB_PASSWORD=wrong bookwatch > "$work/wrong.log" 2>&1 || true) &
wrong=$!

# A receipt in the shared folder is read by itself and waits for approval.
cp "$root/docs/test-receipt.png" "$INBOX_PATH/"
for i in $(seq 90); do found=$(sql "select vendor_name || '|' || total_cents || '|' || tax_cents || '|' || date || '|' || status from receipt"); [ -n "$found" ] && break; sleep 1; done
echo "receipt: $found"
sql "select raw_text from receipt" | sed "s/^/text: /"
echo "$found" | grep -qi 'river hardware|2097|123|2026-12-14|review'
echo "ok: receipt read from the inbox folder"

# The backup from the README, and a restore into an empty installation.
dc exec -T db pg_dump -U bookwatch -Fc bookwatch > "$work/bookwatch.dump"
dc stop bookwatch
dc exec -T db dropdb -U bookwatch bookwatch
dc exec -T db createdb -U bookwatch bookwatch
dc exec -T db pg_restore -U bookwatch -d bookwatch < "$work/bookwatch.dump"
dc start bookwatch
wait_up
[ "$(curl -fsS -H "Authorization: Bearer $token" "$api/me" | jq -r '.companies[0].name')" = "Smoke Test" ]
[ "$(sql 'select count(*) from receipt')" = 1 ]
echo "ok: backup and restore"

wait $wrong
grep -q "can't start: the database refused the password" "$work/wrong.log" || { tail -30 "$work/wrong.log"; exit 1; }
echo "ok: a wrong database password is explained"
