--[=[SDUI_SECTION_V1
{"extension_api":1,"sections":[{"type":"custom.weather","title":"宿迁天气","fields":[{"name":"city","kind":"string","required":true,"max_bytes":18},{"name":"temperature","kind":"integer","required":true,"min":-50,"max":60},{"name":"condition","kind":"string","required":true,"max_bytes":12},{"name":"low","kind":"integer","required":true,"min":-50,"max":60},{"name":"high","kind":"integer","required":true,"min":-50,"max":60},{"name":"humidity","kind":"integer","required":true,"min":0,"max":100},{"name":"wind","kind":"number","required":true,"min":0,"max":99},{"name":"updated","kind":"string","required":true,"max_bytes":5},{"name":"is_day","kind":"boolean","required":true}]},{"type":"custom.dice","title":"骰子","fields":[{"name":"hint","kind":"string","required":false,"max_bytes":64}]}]}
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

local dice_module = {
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


local BG, WHITE, MUTED, BLUE = 0x0B1421, 0xEFF6FF, 0x92A8BD, 0x8EC8FF
local SEGMENTS = { [0]={1,2,3,4,5,6}, {2,3}, {1,2,7,5,4}, {1,2,7,3,4}, {6,7,2,3}, {1,6,7,3,4}, {1,6,7,5,3,4}, {1,2,3}, {1,2,3,4,5,6,7}, {1,2,3,4,6,7} }
local function digit(n,x,y)
  local parts={{3,0,14,3},{17,3,3,12},{17,18,3,12},{3,30,14,3},{0,18,3,12},{0,3,3,12},{3,15,14,3}}
  for _,i in ipairs(SEGMENTS[n]) do local p=parts[i];ui.box(x+p[1],y+p[2],p[3],p[4],WHITE,1) end
end
local function render(body)
  ui.background(BG)
  ui.label(8,7,62,18,body.city,WHITE,2)
  ui.label(77,8,45,17,body.updated,MUTED,1)
  ui.box(8,29,112,1,0x25364A,0)
  local value=body.temperature
  local x=8
  if value<0 then ui.box(x,54,9,3,WHITE,1);x=x+12;value=-value end
  if value>=10 then digit(math.floor(value/10),x,39);x=x+24 end
  digit(value%10,x,39)
  ui.label(x+23,49,24,18,"°C",BLUE,3)
  if string.find(body.condition,"雨",1,true) or body.condition=="RAIN" then
    ui.box(93,44,21,15,BLUE,7)
    ui.box(88,52,32,13,BLUE,6)
    ui.box(94,68,3,7,BLUE,1)
    ui.box(106,68,3,7,BLUE,1)
  elseif body.condition=="CLD" or string.find(body.condition,"云",1,true) then
    ui.box(93,44,21,15,BLUE,7)
    ui.box(88,52,32,13,BLUE,6)
  elseif body.is_day then
    ui.box(94,43,20,20,0xFFD080,10)
    ui.box(100,35,8,4,0xFFD080,1)
    ui.box(100,67,8,4,0xFFD080,1)
    ui.box(86,49,4,8,0xFFD080,1)
    ui.box(118,49,4,8,0xFFD080,1)
  else
    ui.box(94,41,22,22,BLUE,11)
    ui.box(101,37,19,19,BG,10)
  end
  ui.label(83,73,43,18,body.condition,BLUE,1)
  ui.label(8,79,74,17,string.format("%d / %d°C",body.low,body.high),MUTED,1)
  ui.box(8,101,112,1,0x25364A,0)
  ui.label(8,108,114,17,string.format("RH%d%% W%.1f",body.humidity,body.wind),MUTED,1)
  return true
end
dice_module.sections["custom.weather"] = render
return dice_module
