#!/usr/bin/env python3
"""Build the firmware Lua/LVGL renderer on the host; generated dependencies stay in target/."""
import argparse, hashlib, pathlib, subprocess, tarfile, urllib.request, concurrent.futures
ROOT=pathlib.Path(__file__).resolve().parents[2]
BUILD=ROOT/'target/lua-preview'
DEPENDENCIES={'cjson':('v1.7.19','https://codeload.github.com/DaveGamble/cJSON/tar.gz/refs/tags/v1.7.19')}
def main():
 p=argparse.ArgumentParser();p.add_argument('--firmware',type=pathlib.Path,default=ROOT/'ops/lua-preview/firmware');a=p.parse_args()
 profile=__import__('json').loads((ROOT/'ops/lua-preview/profile.json').read_text())
 for relative,digest in profile['inputs'].items():
  if hashlib.sha256((ROOT/'ops/lua-preview'/relative).read_bytes()).hexdigest()!=digest:raise RuntimeError('Profile input mismatch: '+relative)
 BUILD.mkdir(parents=True,exist_ok=True)
 lvgl=BUILD/'lvgl'
 if not lvgl.exists():
  subprocess.run(['git','clone','--depth','1','--filter=blob:none','--sparse','--branch','v9.4.0','https://github.com/lvgl/lvgl.git',str(lvgl)],check=True)
  subprocess.run(['git','-C',str(lvgl),'sparse-checkout','set','src'],check=True)
 commit=subprocess.check_output(['git','-C',str(lvgl),'rev-parse','HEAD'],text=True).strip()
 if commit!='c016f72d4c125098287be5e83c0f1abed4706ee5':raise RuntimeError('Unexpected LVGL source revision')
 if not (a.firmware/'components/sdui_lua_ui/sdui_lua_ui.c').exists():raise RuntimeError('Firmware Lua bridge not found; pass --firmware')
 for name,(version,url) in DEPENDENCIES.items():
  dest=BUILD/name
  if dest.exists():continue
  archive=BUILD/(name+'.tar.gz');urllib.request.urlretrieve(url,archive)
  digest=hashlib.sha256(archive.read_bytes()).hexdigest()
  if digest!='7fa616e3046edfa7a28a32d5f9eacfd23f92900fe1f8ccd988c1662f30454562':raise RuntimeError('cJSON archive checksum mismatch')
  print(name,version,'sha256',digest,flush=True)
  with tarfile.open(archive) as t:
   top=t.getnames()[0].split('/')[0];t.extractall(BUILD,filter='data')
  (BUILD/top).rename(dest)
 source=ROOT/'ops/lua-preview'
 objects=BUILD/'build/objects';objects.mkdir(parents=True,exist_ok=True)
 include=[source/'include',source,BUILD/'lvgl',BUILD/'cjson',a.firmware/'components/sdui_lua_ui/include',a.firmware/'components/lua54/src']
 flags=['clang','-O1','-std=c99','-DLV_CONF_PATH="'+str(source/'lv_conf.h')+'"']+['-I'+str(p.resolve()) for p in include]
 sources=sorted((BUILD/'lvgl/src').rglob('*.c'))+sorted(p for p in (a.firmware/'components/lua54/src').glob('*.c') if p.name not in ('lua.c','luac.c'))+[BUILD/'cjson/cJSON.c',a.firmware/'components/sdui_lua_ui/sdui_lua_ui.c',source/'preview.c']
 def compile_one(path):
  obj=objects/(hashlib.sha256(str(path.resolve()).encode()).hexdigest()[:16]+'.o')
  subprocess.run(flags+['-c',str(path),'-o',str(obj)],check=True)
  return str(obj)
 with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool: compiled=list(pool.map(compile_one,sources))
 subprocess.run(['clang',*compiled,'-lm','-o',str(BUILD/'build/lua-preview')],check=True)
 (BUILD/'build-info.json').write_text(__import__('json').dumps({'lvglVersion':'9.4.0','lvglCommit':commit,'luaVersion':'5.4.8','firmwareBridgeSha256':hashlib.sha256((a.firmware/'components/sdui_lua_ui/sdui_lua_ui.c').read_bytes()).hexdigest()}))
 print(BUILD/'build/lua-preview')
if __name__=='__main__':main()
