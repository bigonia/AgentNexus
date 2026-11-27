--[=[SDUI_SECTION_V1
{"extension_api":1,"sections":[{"type":"custom.success","title":"成功","fields":[{"name":"text","kind":"string","required":true,"max_bytes":24}]},{"type":"custom.fail","title":"失败","fields":[{"name":"text","kind":"string","required":true,"max_bytes":24}]}]}
]=]

-- Existing bridge exposes looping opacity pulses only. Keep the result symbol
-- steady and animate its halo; no frame callback or firmware API extension.
local BG, WHITE = 0x0B1421, 0xEFF6FF
local function render(body, success)
  local color = success and 0x87DDB3 or 0xF39B95
  local haloColor = success and 0x20453E or 0x4A3038
  local discColor = success and 0x142E2C or 0x2D222E
  ui.background(BG)
  local halo = ui.box(32,20,64,64,haloColor,32)
  ui.pulse(halo,48,180,800)
  ui.box(42,30,44,44,discColor,22)
  if success then
    -- Rounded pixel strokes form a checkmark; no icon font dependency.
    for i=0,6 do ui.box(49+i,51+i,5,5,color,2) end
    for i=0,15 do ui.box(55+i,57-i,5,5,color,2) end
  else
    for i=0,16 do
      ui.box(54+i,42+i,5,5,color,2)
      ui.box(70-i,42+i,5,5,color,2)
    end
  end
  local width=0
  for char in string.gmatch(body.text,"[%z\1-\127\194-\244][\128-\191]*") do
    width=width+(#char>=3 and 14 or 8)
  end
  local x=math.max(8,math.floor((128-width)/2))
  ui.label(x,98,128-x-8,20,body.text,WHITE,1)
  return true
end
return { sections = {
  ["custom.success"]=function(body) return render(body,true) end,
  ["custom.fail"]=function(body) return render(body,false) end
} }
