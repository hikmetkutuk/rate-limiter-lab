#!/usr/bin/env bash
# Walks through the rate limits of the running compose stack. Exits with 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")/.."

readonly BASE_URL="http://localhost:8080"
readonly PAYMENTS_URL="$BASE_URL/api/payments"
readonly FREE_KEY="X-API-Key: demo-free-key" # public demo key, not a secret
readonly PRO_KEY="X-API-Key: demo-pro-key"   # public demo key, not a secret
readonly LINE='%{http_code}  limit=%header{x-ratelimit-limit} remaining=%header{x-ratelimit-remaining} retry-after=%header{retry-after}\n'

usage() {
  cat <<'USAGE'
usage: scripts/demo.sh <scenario>

  anonymous               11 requests without a key: the 11th gets 429
  plans                   burst size of the anonymous, free and pro plans
  payments                6 POSTs: the 6th gets 429, a GET still passes
  invalid-key             an unknown API key gets 401
  playground <algorithm>  12 requests to one algorithm (5 per 10 s, per instance):
                          fixed-window | sliding-window-log | sliding-window-counter |
                          token-bucket | leaky-bucket
  distributed             30 requests with in-memory, then with Redis counters
                          (recreates app1, app2 and nginx; leaves the stack on Redis)
  client herd|payments    the retrying Java client (needs Java 25)

All scenarios except "client herd" need the stack: docker compose up -d --build --wait
"anonymous", "plans", "payments", "distributed" and "client payments" clear the demo Redis first.
USAGE
}

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

expect() { # <what> <expected> <actual>
  [ "$2" = "$3" ] || fail "$1: expected $2, got $3"
  echo "ok: $1 = $3"
}

# Prints status and rate limit headers of one request; extra arguments go to curl.
request() {
  curl -sS --max-time 5 -o /dev/null -w "$LINE" "$@"
}

post_payment() {
  request -H "$FREE_KEY" -H "Content-Type: application/json" \
    -d '{"amount":1000,"currency":"EUR"}' "$PAYMENTS_URL"
}

status_of() { # <line printed by request>
  echo "${1%% *}"
}

# Full buckets for everyone. Counters held in app memory are not affected, hence the store check.
reset_limits() {
  local store
  store=$(docker compose exec -T app1 printenv RATELIMIT_STORE) \
    || fail "the stack is not running: docker compose up -d --build --wait"
  [ "$store" = redis ] || fail "this scenario needs RATELIMIT_STORE=redis, the stack uses $store"
  flush_redis
}

flush_redis() {
  docker compose exec -T redis redis-cli FLUSHALL >/dev/null
}

anonymous() {
  reset_limits
  local i line
  for i in $(seq 1 11); do
    line=$(request "$PAYMENTS_URL")
    printf '%2d  %s\n' "$i" "$line"
    [ "$i" -eq 11 ] || [ "$(status_of "$line")" = 200 ] || fail "request $i was not allowed"
  done
  expect "status of request 11" 429 "$(status_of "$line")"
  curl -sS --max-time 5 "$PAYMENTS_URL"
  echo
}

# Sends requests until the first 429; buckets refill meanwhile, so fast plans pass a few more.
burst() { # <plan> <expected limit> [curl arguments]
  local plan=$1 limit=$2 allowed=0 line
  shift 2
  while line=$(request "$@" "$PAYMENTS_URL") && [ "$(status_of "$line")" = 200 ]; do
    allowed=$((allowed + 1))
    [ "$allowed" -lt 200 ] || fail "$plan: no 429 after $allowed requests"
  done
  echo "$plan: $allowed allowed, then $line"
  case "$line" in
    "429  limit=$limit "*) echo "ok: $plan limit = $limit" ;;
    *) fail "$plan: expected 429 with limit $limit" ;;
  esac
}

plans() {
  reset_limits
  burst anonymous 10
  burst free 20 -H "$FREE_KEY"
  burst pro 60 -H "$PRO_KEY"
}

payments() {
  reset_limits
  local i line
  for i in $(seq 1 6); do
    line=$(post_payment)
    printf 'POST %d  %s\n' "$i" "$line"
    [ "$i" -eq 6 ] || [ "$(status_of "$line")" = 201 ] || fail "POST $i was not accepted"
  done
  expect "status of POST 6" 429 "$(status_of "$line")"
  line=$(request -H "$FREE_KEY" "$PAYMENTS_URL")
  echo "GET     $line"
  expect "status of GET" 200 "$(status_of "$line")"
}

invalid_key() {
  local line
  line=$(request -H "X-API-Key: unknown" "$PAYMENTS_URL")
  expect "status with an unknown key" 401 "$(status_of "$line")"
}

playground() { # <algorithm>
  local i
  echo "Always in memory: behind Nginx each of the two instances allows 5."
  for i in $(seq 1 12); do
    printf '%2d  %s\n' "$i" "$(request "$BASE_URL/demo/$1")"
  done
}

# Recreating the containers also empties the in-memory counters.
use_store() { # <memory|redis>
  echo "Starting app1 and app2 with RATELIMIT_STORE=$1 ..."
  RATELIMIT_STORE=$1 docker compose up -d --wait --force-recreate app1 app2 nginx >/dev/null 2>&1 \
    || fail "the stack did not start, see: docker compose logs"
  flush_redis
}

count_allowed() { # <number of requests>
  local i allowed=0
  for i in $(seq 1 "$1"); do
    [ "$(status_of "$(request "$PAYMENTS_URL")")" != 200 ] || allowed=$((allowed + 1))
  done
  echo "$allowed"
}

distributed() {
  echo "30 anonymous requests, limit 10, two instances"
  use_store memory
  expect "allowed with in-memory counters" 20 "$(count_allowed 30)"
  use_store redis
  expect "allowed with Redis counters" 10 "$(count_allowed 30)"
}

client() { # <herd|payments>
  [ "$1" = herd ] || reset_limits
  ./gradlew -q --console=plain :client:run --args="$1"
}

case "${1:-}:${2:-}" in
  anonymous: | plans: | payments: | distributed:) "$1" ;;
  invalid-key:) invalid_key ;;
  playground:?*) playground "$2" ;;
  client:herd | client:payments) client "$2" ;;
  *)
    usage >&2
    exit 2
    ;;
esac
