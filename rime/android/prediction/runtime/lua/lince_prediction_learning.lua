-- 2026-12-19 LIPiston, GPL-3.0-only.
-- Android opt-in learner: requires an owner grant and accepted editor-commit acknowledgement.
local M = {}
local stores = {}
local SLOTS, PER_CONTEXT, MAX_COUNT = 2500, 8, 1000000

local function han(text)
    if not text or text == "" then return false end
    local length = utf8.len(text)
    if not length or length > 16 then return false end
    for _, cp in utf8.codes(text) do
        if not ((cp >= 0x3400 and cp <= 0x4dbf) or (cp >= 0x4e00 and cp <= 0x9fff)
            or (cp >= 0x20000 and cp <= 0x323af)) then return false end
    end
    return true
end

local function hash(text)
    local value = 2166136261
    for i = 1, #text do value = ((value ~ text:byte(i)) * 16777619) & 0xffffffff end
    return value
end

local function permitted(ctx)
    return ctx:get_option("prediction_learning")
        and not ctx:get_option("private_mode")
        and not ctx:get_option("_no_learning")
        and ctx:get_property("lince_prediction_session") ~= ""
end

local function enabled(ctx)
    return permitted(ctx) and ctx:get_option("prediction") and not ctx:get_option("ascii_mode")
end

local function slot(context) return string.format("v1/%04d", hash(context) % SLOTS) end

local function read(db, context)
    local value = db:fetch(slot(context)) or ""
    if #value > 1152 then return {} end
    local header, payload = value:match("^([^\n]+)\n(.*)$")
    if header ~= context then return {} end
    local rows = {}
    for line in payload:gmatch("[^\n]+") do
        local word, manual, selected, time, session, sessions, blocked = line:match(
            "^([^\t]+)\t(%d+)\t(%d+)\t(%d+)\t(%d+)\t(%d+)\t([01])$")
        if not han(word) or #rows == PER_CONTEXT then return {} end
        manual, selected, time, session, sessions = tonumber(manual), tonumber(selected),
            tonumber(time), tonumber(session), tonumber(sessions)
        if manual > MAX_COUNT or selected > MAX_COUNT or sessions > MAX_COUNT
            or time > 10000000000 or session > 0xffffffff then return {} end
        rows[#rows + 1] = {word = word, manual = manual, selected = selected,
            time = time, session = session, sessions = sessions, blocked = blocked == "1"}
    end
    return rows
end

local function write(db, context, rows)
    local lines = {context}
    for _, row in ipairs(rows) do
        lines[#lines + 1] = table.concat({row.word, row.manual, row.selected, row.time,
            row.session, row.sessions, row.blocked and 1 or 0}, "\t")
    end
    local value = table.concat(lines, "\n") .. "\n"
    -- One atomic LevelDB value per direct-mapped slot: crash-safe fixed quota,
    -- no separately mutable size counters, full scans or compaction per key.
    assert(#value <= 1152 and #rows <= PER_CONTEXT)
    return db:update(slot(context), value)
end

local function score(row, now)
    local age = math.max(0, now - row.time)
    return (math.min(row.manual, 1000) * 4 + math.min(row.selected, 1000)) /
        (1 + math.floor(age / (7 * 24 * 60)))
end

local State = {}
State.__index = State

function State:reset()
    self.pending, self.previous = nil, nil
    self.ctx:set_property("lince_prediction_event", "")
    self.ctx:set_property("lince_prediction_personal", "")
end

function State:db(maintenance)
    if not (maintenance and permitted(self.ctx) or enabled(self.ctx)) then return nil end
    local db = self.store.db
    if not db then db = LevelDb("lince_prediction"); self.store.db = db end
    if not db:loaded() and not db:open() then return nil end
    return db
end

function State:lookup(context)
    if not han(context) then return "" end
    local db = self:db()
    if not db then return "" end
    local rows = read(db, context)
    local now = math.floor(os.time() / 60)
    table.sort(rows, function(a, b)
        local sa, sb = score(a, now), score(b, now)
        return sa > sb or (sa == sb and a.word < b.word)
    end)
    local words, weak = {}, 0
    for _, row in ipairs(rows) do
        if not row.blocked then
            local mature = row.manual >= 3 and row.sessions >= 2
            if mature or weak == 0 then
                words[#words + 1] = row.word .. ":" .. (mature and "1" or "0")
                if not mature then weak = weak + 1 end
            end
            if #words == 4 then break end
        end
    end
    return table.concat(words, "\t")
end

function State:observe(text, selection)
    -- An unacknowledged event ends adjacency. Never infer success from refresh.
    if self.pending then self.previous = nil end
    self.pending = nil
    if not enabled(self.ctx) or not self.ctx:get_option("prediction_learning") or not han(text) then
        self:reset(); return
    end
    self.serial = self.serial + 1
    local session = self.ctx:get_property("lince_prediction_session")
    local token = session .. ":" .. self.nonce .. ":" .. self.serial
    self.pending = {token = token, text = text, selection = selection,
        session = session, time = os.time()}
    self.ctx:set_property("lince_prediction_event", token)
end

function State:ack(token)
    local event = self.pending
    if not enabled(self.ctx) then self:reset(); return end
    if not event or event.token ~= token then return end
    if os.time() < event.time or os.time() - event.time > 30 then self:reset(); return end
    self.pending = nil
    self.ctx:set_property("lince_prediction_event", "")
    local previous = self.previous
    if previous and previous.session == event.session and event.time >= previous.time
        and event.time - previous.time <= 30 then
        local db = self:db()
        if db then
            local rows = read(db, previous.text)
            local row
            for _, item in ipairs(rows) do if item.word == event.text then row = item; break end end
            if not row then
                if #rows == PER_CONTEXT then
                    table.sort(rows, function(a, b)
                        return score(a, math.floor(event.time / 60)) < score(b, math.floor(event.time / 60))
                    end)
                    table.remove(rows, 1)
                end
                row = {word = event.text, manual = 0, selected = 0, time = 0,
                    session = 0, sessions = 0, blocked = false}
                rows[#rows + 1] = row
            end
            if not row.blocked then
                local field = event.selection and "selected" or "manual"
                row[field] = math.min(MAX_COUNT, row[field] + 1)
                local session = hash(event.session)
                if row.session ~= session then row.sessions = math.min(MAX_COUNT, row.sessions + 1) end
                row.session, row.time = session, math.floor(event.time / 60)
                local ok = write(db, previous.text, rows)
                if not ok then self:reset(); return end
            end
        end
    end
    self.previous = event
end

function M.new(ctx)
    local name = "lince_prediction"
    if not stores[name] then stores[name] = {users = 0} end
    local state = setmetatable({ctx = ctx, store = stores[name], serial = 0,
        nonce = tostring({}):gsub("[^%w]", "")}, State)
    state.store.users = state.store.users + 1
    state.connection = ctx.property_update_notifier:connect(function(c, name)
        if name == "lince_prediction_session" then state:reset()
        elseif name == "lince_prediction_ack" then
            local token = c:get_property(name)
            if token ~= "" then c:set_property(name, ""); state:ack(token) end
        elseif name == "lince_prediction_reset" then state:reset()
        elseif name == "lince_prediction_clear_confirmed" and permitted(c)
            and c:get_property(name) == c:get_property("lince_prediction_session") then
            -- Owner-only confirmed maintenance action, never bound to a key.
            c:set_property(name, "")
            local db = state:db(true)
            local ok = db ~= nil
            if db then
                for index = 0, SLOTS - 1 do
                    if not db:erase(string.format("v1/%04d", index)) then ok = false end
                end
            end
            state:reset()
            c:set_property("lince_prediction_clear_result", ok and "done" or "failed")
        end
    end)
    return state
end

function State:close()
    self.connection:disconnect()
    self:reset()
    self.store.users = self.store.users - 1
    if self.store.users == 0 then
        if self.store.db then self.store.db:close() end
        stores.lince_prediction = nil
    end
end

function M.func(_, seg, env)
    if not seg:has_tag("prediction") or not enabled(env.engine.context) then return end
    for item in env.engine.context:get_property("lince_prediction_personal"):gmatch("[^\t]+") do
        local word, mature = item:match("^([^:]+):([01])$")
        if han(word) then
            local candidate = Candidate("prediction", seg.start, seg._end, word, "个人")
            candidate.quality = mature == "1" and 1 or -1
            yield(candidate)
        end
    end
end

return M
