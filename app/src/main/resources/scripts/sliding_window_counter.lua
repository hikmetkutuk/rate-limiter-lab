-- Sliding window counter: the Redis counterpart of core/SlidingWindowCounterRateLimiter.java.
-- estimate = previous * (1 - elapsed / W) + current; a request passes when estimate + permits <= limit.
--
-- KEYS[1]  counter key (hash: start, prev, cur)
-- ARGV[1]  limit
-- ARGV[2]  window_ms
-- ARGV[3]  permits (1..limit; the Java caller checks the range)
-- ARGV[4]  now_ms: empty means Redis TIME (only tests fill it in)
--
-- Returns {allowed (0/1), remaining, reset_at_ms (epoch), retry_after_ms}

local limit = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local permits = tonumber(ARGV[3])
local now = tonumber(ARGV[4])
if not now then
  local time = redis.call('TIME')
  now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
end

local window_start = now - (now % window)
local state = redis.call('HMGET', KEYS[1], 'start', 'prev', 'cur')
local start = tonumber(state[1]) or window_start
local prev = tonumber(state[2]) or 0
local cur = tonumber(state[3]) or 0

-- In a new window the current count becomes "previous"; after a skipped window both are zero.
-- The Redis clock can move back after a failover: the counts then stay in the later window.
if window_start > start then
  if window_start == start + window then
    prev = cur
  else
    prev = 0
  end
  cur = 0
  start = window_start
end

local elapsed = math.max(0, now - start)
local estimate = prev * (1 - elapsed / window) + cur
local allowed = 0
local remaining
local retry_after = 0
if estimate + permits <= limit then
  cur = cur + permits
  allowed = 1
  remaining = math.max(0, math.floor(limit - (estimate + permits)))
else
  remaining = math.max(0, math.floor(limit - estimate))
  local free = limit - cur - permits
  if free >= 0 then
    -- Fits in this window once the previous count's weight has shrunk enough.
    retry_after = math.ceil(start + window * (1 - free / prev) - now)
  else
    -- Fits in the next window once the current count has become "previous" and faded enough.
    retry_after = math.ceil(start + window + window * (1 - (limit - permits) / cur) - now)
  end
end

-- The moment the estimate drops to zero (x-ratelimit-reset).
local reset_at = now
if cur > 0 then
  reset_at = start + 2 * window
elseif prev > 0 then
  reset_at = start + window
end

redis.call('HSET', KEYS[1], 'start', start, 'prev', prev, 'cur', cur)
-- After start + 2W both counts have no effect: the state equals a missing key.
redis.call('PEXPIRE', KEYS[1], start + 2 * window - now)

return {allowed, remaining, reset_at, retry_after}
