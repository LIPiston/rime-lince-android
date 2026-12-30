-- SPDX-License-Identifier: GPL-3.0-only
-- Android probe metadata. Ordinary menus and learning are unchanged.
local function ascii_kind(value)
  if type(value) ~= "string" then return "other" end
  if #value < 1 or #value > 24 then return "other" end
  local out = {}
  for i = 1, #value do
    local byte = string.byte(value, i)
    if byte >= 65 and byte <= 90 then byte = byte + 32 end
    if byte < 97 or byte > 122 then return "other" end
    out[i] = string.char(byte)
  end
  return table.concat(out)
end

local function utf8_length(text)
  if type(text) ~= "string" or text == "" then return 0 end
  if utf8 and utf8.len then
    return utf8.len(text) or 0
  end
  local count, i, length = 0, 1, #text
  while i <= length do
    local byte = string.byte(text, i)
    local extra
    if byte < 0x80 then
      extra = 0
    elseif byte >= 0xC2 and byte <= 0xDF then
      extra = 1
    elseif byte >= 0xE0 and byte <= 0xEF then
      extra = 2
    elseif byte >= 0xF0 and byte <= 0xF4 then
      extra = 3
    else
      return 0
    end
    if i + extra > length then return 0 end
    if extra >= 1 then
      local second = string.byte(text, i + 1)
      if second < 0x80 or second > 0xBF then return 0 end
      if byte == 0xE0 and second < 0xA0 then return 0 end
      if byte == 0xED and second > 0x9F then return 0 end
      if byte == 0xF0 and second < 0x90 then return 0 end
      if byte == 0xF4 and second > 0x8F then return 0 end
    end
    for j = 2, extra do
      local continuation = string.byte(text, i + j)
      if continuation < 0x80 or continuation > 0xBF then return 0 end
    end
    count = count + 1
    i = i + extra + 1
  end
  return count
end

return function(input, env)
  local context = env.engine.context
  local probe = context:get_option("_lince_correction_probe")
    and context:get_option("private_mode") and context:get_option("_no_learning")
  for cand in input:iter() do
    if probe then
      local genuine = cand:get_genuine()
      local phrase = genuine and genuine:to_phrase()
      local weight = phrase and phrase.weight
      if weight and weight == weight and weight <= 0 and weight > -10000 then
        -- quality is often zero for composed sentences. Phrase.weight also
        -- exposes Sentence's accumulated dictionary/grammar log weight.
        local kind = ascii_kind(genuine and genuine.type)
        local metadata = string.format("LC2:%d:%d:%.12g:%s:%d",
          cand.start, cand._end, weight, kind, utf8_length(cand.text))
        yield(ShadowCandidate(cand, cand.type, cand.text, metadata, false))
      else
        yield(cand)
      end
    else
      yield(cand)
    end
  end
end
