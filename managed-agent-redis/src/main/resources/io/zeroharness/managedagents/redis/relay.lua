-- Managed Agent X relay v1. All three keys share a Redis Cluster slot.
local state, stream, lease = KEYS[1], KEYS[2], KEYS[3]
local op, token = ARGV[1], ARGV[2]
local retention = 86400000
local function touch()
    redis.call('PEXPIRE', state, retention)
    redis.call('PEXPIRE', stream, retention)
end
if op == 'claim' then
    local binding, fingerprint, ttl = ARGV[3], ARGV[4], tonumber(ARGV[5])
    if not ttl or ttl < 100 or ttl > 3600000 then return redis.error_reply('INVALID_LEASE') end
    local existing = redis.call('HGET', state, 'binding')
    local mode = 'takeover'
    if not existing then
        if fingerprint == '' then return redis.error_reply('RUN_EXPIRED_OR_MISSING') end
        mode = 'new'
    elseif existing ~= binding or (fingerprint ~= '' and redis.call('HGET', state, 'input') ~= fingerprint) then
        return redis.error_reply('RUN_CONFLICT')
    elseif redis.call('HEXISTS', state, 'terminal') == 1 then
        return {'closed'}
    end
    if not redis.call('SET', lease, token, 'NX', 'PX', ttl) then return {'busy'} end
    if mode == 'new' then redis.call('HSET', state, 'binding', binding, 'input', fingerprint) end
    touch()
    return {mode, redis.call('HGET', state, 'reference') or ''}
end
if redis.call('EXISTS', state) == 0 then return redis.error_reply('RUN_EXPIRED_OR_MISSING') end
if op == 'read' then
    local cursor = ARGV[3]
    if not string.match(cursor, '^%d+%-%d+$') then return redis.error_reply('INVALID_CURSOR') end
    if cursor ~= '0-0' and #redis.call('XRANGE', stream, cursor, cursor, 'COUNT', 1) == 0 then
        return redis.error_reply('CURSOR_GAP')
    end
    local page = redis.call('XRANGE', stream, '(' .. cursor, '+', 'COUNT', 64)
    local terminal = redis.call('HGET', state, 'terminal')
    local done = terminal and (terminal == cursor or (#page > 0 and page[#page][1] == terminal))
    return {done and 'closed' or 'open', page}
end
if redis.call('GET', lease) ~= token then return redis.error_reply('LEASE_LOST') end
if op == 'release' then return redis.call('DEL', lease) end
if op == 'renew' then
    redis.call('PEXPIRE', lease, ARGV[3])
    touch()
    return 1
end
if op == 'publish' then
    local source, kind, data, terminal = ARGV[3], ARGV[4], ARGV[5], ARGV[6]
    if source == '' or #source > 4096 or not string.match(kind, '^[%w_.-]+$') then
        return redis.error_reply('INVALID_EVENT')
    end
    if #data > 1048576 then return redis.error_reply('EVENT_TOO_LARGE') end
    local field = 'event:' .. source
    local digest = redis.sha1hex(kind .. ':' .. terminal .. ':' .. data)
    local prior = redis.call('HGET', state, field)
    if prior then
        if string.sub(prior, 1, 40) ~= digest then return redis.error_reply('EVENT_CONFLICT') end
        return string.sub(prior, 42)
    end
    if redis.call('HEXISTS', state, 'terminal') == 1 then return redis.error_reply('RUN_CLOSED') end
    if terminal ~= '1' and redis.call('XLEN', stream) >= 8191 then return redis.error_reply('STREAM_FULL') end
    local id = redis.call('XADD', stream, '*', 'type', kind, 'data', data, 'terminal', terminal)
    redis.call('HSET', state, field, digest .. ':' .. id)
    if terminal == '1' then redis.call('HSET', state, 'terminal', id) end
    touch()
    return id
end
if op == 'bind' then
    if redis.call('HEXISTS', state, 'terminal') == 1 then return redis.error_reply('RUN_CLOSED') end
    local old = redis.call('HGET', state, 'reference')
    if ARGV[3] == '' or (old and old ~= ARGV[3]) then return redis.error_reply('REFERENCE_CONFLICT') end
    redis.call('HSET', state, 'reference', ARGV[3])
    touch()
    return 1
end
return redis.error_reply('UNKNOWN_OPERATION')
