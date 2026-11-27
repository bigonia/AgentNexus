--[=[SDUI_SECTION_V1
{"extension_api":1,"sections":[{"type":"custom.dice","title":"骰子","fields":[{"name":"hint","kind":"string","required":false,"max_bytes":64}]}]}
]=]

local FACES = {
  {{2,2}},
  {{1,1},{3,3}},
  {{1,1},{2,2},{3,3}},
  {{1,1},{3,1},{1,3},{3,3}},
  {{1,1},{3,1},{2,2},{1,3},{3,3}},
  {{1,1},{3,1},{1,2},{3,2},{1,3},{3,3}},
}

local GOLD = 0xFFC24A
local INK  = 0x10151F
local BONE = 0xFBF7EC

return {
  sections = {
    ["custom.dice"] = function(body)
      local w, h = ui.size()
      local n = math.random(1, 6)
      local side = math.floor(math.min(w - 40, h - 110) * 0.86)
      if side < 60 then side = 60 end
      local x0 = math.floor((w - side) / 2)
      local y0 = 44 + math.floor((h - 76 - side) / 2)
      if y0 < 44 then y0 = 44 end
      ui.background(0x0B1220)
      ui.label(0, 8, w, 30, "摇 骰 子", 0x9FE8FF, 2)
      ui.box(x0 - 7, y0 - 7, side + 14, side + 14, GOLD, 20)
      ui.box(x0, y0, side, side, BONE, 15)
      local r = math.floor(side * 0.085)
      if r < 4 then r = 4 end
      local face = FACES[n]
      local i = 1
      while i <= #face do
        local p = face[i]
        local cx = x0 + math.floor(side * (p[1] * 2 - 1) / 6)
        local cy = y0 + math.floor(side * (p[2] * 2 - 1) / 6)
        ui.box(cx - r, cy - r, r * 2, r * 2, INK, r)
        i = i + 1
      end
      local hint = "按一下 PLUS 键再摇"
      if body then
        if body.hint and body.hint ~= "" then hint = body.hint end
      end
      ui.label(0, h - 26, w, 22, hint, 0x7A8CA3, 1)
      return true
    end,
  },
}
