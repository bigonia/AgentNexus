#!/usr/bin/env python3
"""Serve local Lua previews; POST /api/render does not deploy or contact devices."""
import argparse,base64,http.server,json,pathlib,tempfile
from render import render,ROOT
WEB=ROOT/'src/main/resources/static/lua-weather'
class Handler(http.server.SimpleHTTPRequestHandler):
 def __init__(self,*args,**kwargs):super().__init__(*args,directory=str(WEB),**kwargs)
 def do_POST(self):
  if self.path!='/api/render':self.send_error(404);return
  try:
   if self.headers.get('Origin') and self.headers['Origin'] not in [f'http://{self.headers.get("Host")}']:raise ValueError('Origin mismatch')
   size=int(self.headers.get('Content-Length',0))
   if size<1 or size>100000:raise ValueError('Invalid request size')
   data=json.loads(self.rfile.read(size));source=data.get('source',(WEB/'module.lua').read_text());body=data['body']
   if not isinstance(source,str) or len(source.encode())>65536:raise ValueError('Lua source limit exceeded')
   with tempfile.TemporaryDirectory() as d:
    image=pathlib.Path(d)/'preview.png';report=render(source,body,image,min(60000,max(0,int(data.get('tick',0)))))
    payload={'png':base64.b64encode(image.read_bytes()).decode(),'report':report}
   status=200
  except Exception as e:payload={'error':str(e)};status=400
  encoded=json.dumps(payload,ensure_ascii=False).encode();self.send_response(status);self.send_header('Content-Type','application/json; charset=utf-8');self.send_header('Content-Length',str(len(encoded)));self.end_headers();self.wfile.write(encoded)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--port',type=int,default=18089);a=p.parse_args();print(f'http://127.0.0.1:{a.port}/',flush=True);http.server.ThreadingHTTPServer(('127.0.0.1',a.port),Handler).serve_forever()
