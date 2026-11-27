--[=[SDUI_SECTION_V1
{"extension_api":1,"sections":[{"type":"custom.text","title":"文本","fields":[{"name":"title","kind":"string","required":true,"max_bytes":21},{"name":"text","kind":"string","required":true,"max_bytes":72}]},{"type":"custom.menu","title":"菜单","fields":[{"name":"title","kind":"string","required":true,"max_bytes":18},{"name":"item1","kind":"string","required":true,"max_bytes":18},{"name":"item2","kind":"string","required":true,"max_bytes":18},{"name":"item3","kind":"string","required":true,"max_bytes":18},{"name":"selected","kind":"integer","required":true,"min":1,"max":3}]},{"type":"custom.metrics","title":"指标","fields":[{"name":"title","kind":"string","required":true,"max_bytes":18},{"name":"value","kind":"integer","required":true,"min":-99,"max":999},{"name":"unit","kind":"string","required":true,"max_bytes":6},{"name":"detail1","kind":"string","required":true,"max_bytes":21},{"name":"detail2","kind":"string","required":true,"max_bytes":21}]}]}
]=]

-- Visual prototypes. Field limits and three menu rows are preview constraints,
-- not a change to the native template contracts or terminal input handling.
local BG, WHITE, BLUE, MUTED = 0x0B1421, 0xEFF6FF, 0x8EC8FF, 0x92A8BD
local LINE, CARD = 0x25364A, 0x14283C
local function header(title)
  ui.background(BG)
  ui.box(10, 12, 3, 14, BLUE, 1)
  ui.label(20, 10, 100, 20, title, WHITE, 2)
  ui.box(10, 35, 108, 1, LINE, 0)
end
local SEGMENTS = { [0]={1,2,3,4,5,6}, {2,3}, {1,2,7,5,4}, {1,2,7,3,4}, {6,7,2,3}, {1,6,7,3,4}, {1,6,7,5,3,4}, {1,2,3}, {1,2,3,4,5,6,7}, {1,2,3,4,6,7} }
local function digit(n,x,y)
  local parts={{3,0,14,3},{17,3,3,12},{17,18,3,12},{3,30,14,3},{0,18,3,12},{0,3,3,12},{3,15,14,3}}
  for _,i in ipairs(SEGMENTS[n]) do
    local p=parts[i]; ui.box(x+p[1],y+p[2],p[3],p[4],WHITE,1)
  end
end
return { sections = {
  ["custom.text"] = function(body)
    header(body.title)
    ui.label(12, 47, 104, 64, body.text, WHITE, 1)
    return true
  end,
  ["custom.menu"] = function(body)
    header(body.title)
    for i=1,3 do
      local y=42+(i-1)*27
      if i==body.selected then
        ui.box(8,y,112,25,CARD,7)
        ui.box(8,y+6,3,13,BLUE,1)
        ui.label(17,y+4,86,18,body["item"..i],WHITE,1)
        -- Small geometric chevron avoids reliance on icon-font glyphs.
        ui.box(109,y+9,2,2,BLUE,0)
        ui.box(111,y+11,2,2,BLUE,0)
        ui.box(109,y+13,2,2,BLUE,0)
      else
        ui.label(17,y+4,94,18,body["item"..i],MUTED,1)
      end
    end
    return true
  end,
  ["custom.metrics"] = function(body)
    header(body.title)
    local text=string.format("%d",body.value)
    local x=12
    for i=1,#text do
      local char=string.sub(text,i,i)
      if char=="-" then ui.box(x,62,10,3,WHITE,1);x=x+14
      else digit(tonumber(char),x,47);x=x+22 end
    end
    ui.label(x+2,60,118-x-2,18,body.unit,BLUE,1)
    ui.box(8,90,112,32,CARD,7)
    ui.label(14,92,100,16,body.detail1,MUTED,1)
    ui.label(14,106,100,16,body.detail2,MUTED,1)
    return true
  end
} }
