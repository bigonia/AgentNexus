#!/usr/bin/env python3
"""Render a Lua page with the firmware bridge; save PNG and a text-layout report."""
import argparse,hashlib,json,pathlib,subprocess,tempfile
from PIL import Image
ROOT=pathlib.Path(__file__).resolve().parents[2]
def render(source,body,output,tick=0):
 output=pathlib.Path(output);output.parent.mkdir(parents=True,exist_ok=True)
 with tempfile.TemporaryDirectory() as directory:
  tmp=pathlib.Path(directory);(tmp/'source.lua').write_text(source);(tmp/'body.json').write_text(json.dumps(body,ensure_ascii=False))
  result=subprocess.run([str(ROOT/'target/lua-preview/build/lua-preview'),str(tmp/'source.lua'),str(tmp/'body.json'),str(tmp/'screen.ppm'),str(tick)],capture_output=True,text=True,timeout=8)
  if result.returncode:raise ValueError(result.stderr[-4000:])
  Image.open(tmp/'screen.ppm').save(output)
  report=json.loads(result.stdout);report['sourceSha256']=hashlib.sha256(source.encode()).hexdigest();report['build']=json.loads((ROOT/'target/lua-preview/build-info.json').read_text());report['warnings']=[item for item in report['labels'] if item['overflow'] or item['missingGlyphs']]
  return report
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('source',type=pathlib.Path);p.add_argument('body',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);p.add_argument('--tick',type=int,default=0);a=p.parse_args()
 report=render(a.source.read_text(),json.loads(a.body.read_text()),a.output,a.tick);a.output.with_suffix('.json').write_text(json.dumps(report,ensure_ascii=False,indent=2));print(json.dumps(report,ensure_ascii=False))
