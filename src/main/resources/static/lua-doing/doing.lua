--[=[SDUI_SECTION_V1
{"extension_api":1,"sections":[{"type":"custom.doing","title":"执行中","fields":[{"name":"text","kind":"string","required":true,"max_bytes":24}]}]}
]=]

-- Prototype only: one native template, one text field, no Lua frame loop.
-- Colors follow the existing weather page. ui.pulse runs in LVGL.
local BG = 0x0B1421
local BLUE = 0x8EC8FF
local WHITE = 0xEFF6FF

return {
  sections = {
    ["custom.doing"] = function(body)
      ui.background(BG)
      -- Three nested lights make one soft, slow breathing signal.
      -- Every animation shares a 1600 ms cycle; geometry stays fixed.
      local halo = ui.box(32, 20, 64, 64, 0x1C3B58, 32)
      local glow = ui.box(42, 30, 44, 44, 0x365E7E, 22)
      local core = ui.box(52, 40, 24, 24, BLUE, 12)
      ui.pulse(halo, 32, 160, 800)
      ui.pulse(glow, 48, 190, 800)
      ui.pulse(core, 100, 255, 800)
      -- ui.label is left aligned in the current bridge. Center short text
      -- by its fixed 14 px Chinese / approximate Latin glyph advances.
      local text = body.text
      local width = 0
      for char in string.gmatch(text, "[%z\1-\127\194-\244][\128-\191]*") do
        width = width + (#char >= 3 and 14 or 8)
      end
      local x = math.max(8, math.floor((128 - width) / 2))
      ui.label(x, 98, 128 - x - 8, 20, text, WHITE, 1)
      return true
    end,
  },
}
