#!/usr/bin/env python3
"""Generate frozen comparison cases from the exact Lua module deployed to the device."""
import hashlib,json,pathlib
from render import render,ROOT
WEB=ROOT/'src/main/resources/static/lua-weather'
def main():
 source=(WEB/'module.lua').read_text();fields=json.loads((WEB/'fields.json').read_text());base={'type':'custom.weather',**fields}
 cases={'deployed':base,'day':{**base,'temperature':26,'low':19,'high':29,'condition':'晴','updated':'12:00','is_day':True},'cold':{**base,'temperature':-12,'low':-18,'high':-7,'condition':'COLD','humidity':100,'wind':9.9},'rain':{**base,'temperature':17,'low':14,'high':19,'condition':'中雨','humidity':96,'wind':4.2,'is_day':True}}
 manifest={'date':json.loads((WEB/'weather-data.json').read_text())['current']['time'][:10],'sha256':hashlib.sha256(source.encode()).hexdigest(),'deploymentStatus':'待部署','cases':{}}
 previous=WEB/'preview.json'
 if previous.exists():
  saved=json.loads(previous.read_text())
  if saved.get('sha256')==manifest['sha256'] and saved.get('cases',{}).get('deployed',{}).get('body')==base:
   for key in ('deploymentStatus','resourceSha256'):
    if key in saved:manifest[key]=saved[key]
 for name,body in cases.items():
  image=WEB/(name+'.png');report=render(source,body,image)
  image.with_suffix('.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
  manifest['cases'][name]={'body':body,'image':name+'.png','report':name+'.json'}
  print(name,'text issues:',len(report['warnings']))
 (WEB/'preview.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
if __name__=='__main__':main()
