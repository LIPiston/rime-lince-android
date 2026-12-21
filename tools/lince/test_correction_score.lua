-- SPDX-License-Identifier: LGPL-2.1-or-later
local filter = dofile(assert(arg[1]))
local options, output = {}, {}
local env = {engine = {context = {
  get_option = function(_, name) return options[name] or false end
}}}
local function candidate(weight, start, finish)
  local c = {type = "sentence", text = "整句", comment = "原注释", quality = 0,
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
assert(wrapped.original == c and wrapped.comment == "LC1:0:6:-12.5")
assert(c.comment == "原注释" and c.quality == 0, "probe mutated underlying candidate")
for _, invalid in ipairs({candidate(nil), candidate(0/0), candidate(math.huge),
    candidate(-math.huge), candidate(1), candidate(-10000)}) do
  assert(run(invalid) == invalid, "invalid weight escaped")
end
assert(run(candidate(-2, 1, 4)).comment == "LC1:1:4:-2", "coverage metadata lost")
print("PASS: correction metadata only in private non-learning probes; no source mutation")
