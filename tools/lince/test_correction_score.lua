-- SPDX-License-Identifier: LGPL-2.1-or-later
local filter = dofile(assert(arg[1]))
local options, output = {}, {}
local env = {engine = {context = {
  get_option = function(_, name) return options[name] or false end
}}}
local function candidate(weight, start, finish, kind, text)
  local c = {type = kind == nil and "sentence" or kind,
    text = text == nil and "整句" or text, comment = "原注释", quality = 0,
    start = start or 0, _end = finish or 6}
  function c:get_genuine() return self end
  function c:to_phrase() return weight and {weight = weight} or nil end
  return c
end
function ShadowCandidate(c, kind, text, comment, inherit)
  assert(inherit == false)
  return {original = c, type = kind, text = text, comment = comment}
end
function yield(c) output[#output + 1] = c end
local function run(c)
  output = {}
  local used = false
  filter({iter = function() return function()
    if used then return nil end
    used = true
    return c
  end end}, env)
  assert(#output == 1)
  return output[1]
end
local c = candidate(-12.5)
for _, settings in ipairs({{}, {_lince_correction_probe = true},
    {_lince_correction_probe = true, private_mode = true},
    {private_mode = true, _no_learning = true}}) do
  options = settings
  assert(run(c) == c, "ordinary/private-only menus were modified")
end
options = {_lince_correction_probe = true, private_mode = true, _no_learning = true}
local wrapped = run(c)
assert(wrapped.original == c and wrapped.comment == "LC2:0:6:-12.5:sentence:2")
assert(wrapped.type == "sentence" and wrapped.text == "整句")
assert(c.comment == "原注释" and c.quality == 0, "probe mutated underlying candidate")
for _, invalid in ipairs({candidate(nil), candidate(0/0), candidate(math.huge),
    candidate(-math.huge), candidate(1), candidate(-10000)}) do
  assert(run(invalid) == invalid, "invalid weight escaped")
end
assert(run(candidate(0)).comment == "LC2:0:6:0:sentence:2", "zero weight rejected")
assert(run(candidate(-2, 1, 4)).comment == "LC2:1:4:-2:sentence:2", "coverage metadata lost")
assert(run(candidate(-3, 0, 6, "phrase", "你好")).comment == "LC2:0:6:-3:phrase:2")
assert(run(candidate(-3, 0, 6, "table", "a")).comment == "LC2:0:6:-3:table:1")
assert(run(candidate(-3, 0, 6, "completion", "abc")).comment == "LC2:0:6:-3:completion:3")
assert(run(candidate(-3, 0, 6, "Phrase", "你好")).comment == "LC2:0:6:-3:phrase:2",
  "kind was not normalized to lowercase ASCII")
assert(run(candidate(-3, 0, 6, "TABLE", "你好")).comment == "LC2:0:6:-3:table:2")
local missing = candidate(-3, 0, 6, "sentence", "你好")
missing.type = nil
assert(run(missing).comment == "LC2:0:6:-3:other:2", "missing kind did not fall back")
for _, kind in ipairs({"", "bad-kind", "with space", "ph2", "PHASE2",
    string.rep("a", 25), "é"}) do
  assert(run(candidate(-3, 0, 6, kind, "你好")).comment == "LC2:0:6:-3:other:2",
    "invalid kind escaped: " .. kind)
end
assert(run(candidate(-3, 0, 6, "phrase", "你好世界")).comment == "LC2:0:6:-3:phrase:4",
  "Chinese code points miscounted")
assert(run(candidate(-3, 0, 6, "phrase", "😀a")).comment == "LC2:0:6:-3:phrase:2",
  "supplementary code point miscounted")
for _, text in ipairs({"", "\255", "\128", "\228\189", "\192\175", "\237\160\128"}) do
  assert(run(candidate(-3, 0, 6, "phrase", text)).comment == "LC2:0:6:-3:phrase:0",
    "empty or invalid UTF-8 was not reported as zero")
end
print("PASS: LC2 metadata only in private non-learning probes; kind, code points and no mutation")
