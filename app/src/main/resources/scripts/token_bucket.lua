-- Token bucket: the Redis counterpart of core/TokenBucketRateLimiter.java.
-- The script runs as one unit: no other request can slip in between read, compute and write.
--
-- KEYS[1]  bucket key (hash: tokens, ts)
-- ARGV[1]  capacity (limit)
-- ARGV[2]  refill_per_second
-- ARGV[3]  permits (1..capacity; the Java caller checks the range)
-- ARGV[4]  now_ms: empty means Redis TIME. The application always sends it empty; only tests fill
--          it in to give the script the same clock as the in-memory limiter.
--
-- Returns {allowed (0/1), remaining, reset_at_ms (epoch), retry_after_ms}

local capacity = tonumber(ARGV[1])
local refill_per_ms = tonumber(ARGV[2]) / 1000
local permits = tonumber(ARGV[3])
local now = tonumber(ARGV[4])
if not now then
  local time = redis.call('TIME')
  now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
end

local state = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1]) or capacity
local last = tonumber(state[2]) or now
-- The Redis clock can move back after a failover: refilling then pauses until it reaches the last
-- refill again. Storing the earlier time would refill the same period twice.
local refilled_at = math.max(last, now)
tokens = math.min(capacity, tokens + (refilled_at - last) * refill_per_ms)

local allowed = 0
local retry_after = 0
if tokens >= permits then
  tokens = tokens - permits
  allowed = 1
else
  retry_after = refilled_at + math.ceil((permits - tokens) / refill_per_ms) - now
end

-- A full bucket behaves like a missing key, so the key expires exactly then
-- (the in-memory evictIdle() counterpart).
local full_at = refilled_at + math.ceil((capacity - tokens) / refill_per_ms)
-- %.17g keeps every bit of the double, whatever number conversion the Redis version uses.
redis.call('HSET', KEYS[1], 'tokens', string.format('%.17g', tokens), 'ts', refilled_at)
redis.call('PEXPIRE', KEYS[1], math.max(1, full_at - now))

return {allowed, math.floor(tokens), full_at, retry_after}
