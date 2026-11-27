#!/usr/bin/env python3
"""Focused native acceptance, deliberately without device/network calls."""
import hashlib, json, pathlib, subprocess
ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKER = ROOT / 'ops/lua-preview/worker.py'

def run(source, fields=None):
    request = {'source': source, 'cases': [{'id': 'sample', 'sectionType': 'custom.status', 'fields': fields or {'message': 'Ready'}}]}
    result = subprocess.run(['python3', str(WORKER)], input=json.dumps(request), capture_output=True, text=True, timeout=10, check=True)
    return json.loads(result.stdout)['cases'][0]

head = '--[=[SDUI_SECTION_V1\n{"extension_api":1,"sections":[{"type":"custom.status","title":"Status","fields":[{"name":"message","kind":"string","required":true,"max_bytes":512}]}]}\n]=]\n'
def module(callback):
    return head + 'return {sections={["custom.status"]=function(body) ' + callback + ' return true end}}'
normal = module('ui.label(0,0,128,128,body.message,0xffffff,1)')
a, b = run(normal), run(normal)
assert a['publishable'] and a['png'] == b['png']
assert not run(normal, {'message': '迁湿风云'})['publishable']
assert not run(module('ui.label(0,0,10,5,body.message,0xffffff,1)'))['publishable']
assert not run(module('while true do end'))['publishable']
assert not run(module('ui.box(127,0,4,4,0,0)'))['publishable']
assert not run(module('math.randomseed(1)'))['publishable']
assert not run(module('ui.pulse(ui.box(0,0,8,8,0,0),0,255,1000)'))['publishable']
random = module('ui.label(0,0,128,128,tostring(math.random(1,100000)),0xffffff,1)')
assert run(random)['png'] == run(random)['png']
assert not run(normal, {'badField': 'unknown'})['publishable']
print('Native checks passed: image repeatability, missing glyphs, overflow, instruction limit, geometry, seed/pulse rejection, field contract.')
