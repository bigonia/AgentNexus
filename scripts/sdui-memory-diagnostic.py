#!/usr/bin/env python3
"""Two-minute font, memory recovery and audio diagnostic. Credentials are read from a local ignored file."""
import argparse
from collections import Counter
import datetime as dt
import hashlib
import json
import math
from pathlib import Path
import struct
import time
import urllib.error
import urllib.request
import uuid

# New-character phase uses the first 80 distinct common Chinese characters, 20 per page.
CHARACTERS = ''.join(dict.fromkeys(
    '的一是不了在人有我他这中大来上个国到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目华米四季春夏秋冬风雨云花草树木河湖星光') )
PAGES = [
    ('text_section', {'title': '内存测试', 'text': '设备运行正常正在进行固定内容测试'}),
    ('status_section', {'title': '运行状态', 'value': '正常', 'description': '固定内容重复显示'}),
    ('metrics_section', {'title': '设备指标', 'items': [
        {'label': '温度', 'value': '25', 'unit': 'C'},
        {'label': '进度', 'value': '80', 'unit': '%'}]}),
    ('chart_section', {'title': '变化趋势', 'points': [0, 10, 5, 20, 15, 30]}),
    ('menu_section', {'title': '功能菜单', 'items': [
        {'label': '查看状态', 'token': 'memory-status'},
        {'label': '返回首页', 'token': 'memory-home'}]})]
PCM = b''.join(struct.pack('<h', int(3000 * math.sin(2 * math.pi * 440 * n / 22050)))
               for n in range(22050 * 4))

class Run:
    def __init__(self, args):
        self.args = args
        token_file = Path(args.token_file)
        if not token_file.is_file():
            raise SystemExit(f'请将 Token 保存到本地文件：{token_file}')
        self.token = token_file.read_text(encoding='utf-8').strip()
        if not self.token:
            raise SystemExit(f'Token 文件为空：{token_file}')
        self.out = Path(args.output)
        self.out.mkdir(parents=True, exist_ok=False)
        self.logfile = (self.out / 'platform-stages.jsonl').open('w', encoding='utf-8')
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.base = args.base_url.rstrip('/')
        self.prefix = '/api/v1/sdui/debug/' + args.device
        self.failures = 0
        self.requests = 0
        self.stage = 'preflight'
        self.started = time.monotonic()
        self.stats = {}
        self.errors = Counter()
        self.skipped = 0
        self.inflight = None
        self.round = None
        self.emit('manifest', device=args.device, pcm_sha256=hashlib.sha256(PCM).hexdigest(),
                  pcm_bytes=len(PCM), sample_rate=22050, channels=1, format='pcm_s16le',
                  scenario='font-memory-audio-2min',
                  expected_cjk_policy='CJK cache policy: bitmap=PSRAM body=32 title=24 kerning=off',
                  characters=CHARACTERS[:80], character_count=len(CHARACTERS[:80]))

    def emit(self, event, **values):
        row = dict(time=dt.datetime.now().astimezone().isoformat(), stage=self.stage,
                   event=event, round=self.round, **values)
        line = json.dumps(row, ensure_ascii=False)
        self.logfile.write(line + '\n')
        self.logfile.flush()
        print(line, flush=True)

    def wait(self, seconds):
        self.emit('idle_start', seconds=seconds)
        remaining = seconds
        while remaining:
            interval = min(10, remaining)
            time.sleep(interval)
            remaining -= interval
            if remaining:
                self.emit('idle_progress', remaining_seconds=remaining)
        self.emit('idle_end', seconds=seconds)

    def request(self, label, path, body=None, binary=False, delay=1):
        request_id = str(uuid.uuid4())
        data = body if binary else (json.dumps(body, ensure_ascii=False).encode() if body is not None else None)
        self.inflight = {'label': label, 'client_id': request_id}
        self.emit('request_start', label=label, client_id=request_id)
        started = time.monotonic()
        result = None
        error_kind = None
        try:
            req = urllib.request.Request(self.base + path, data=data, headers={
                'Authorization': 'Bearer ' + self.token,
                'X-Request-ID': request_id,
                'Content-Type': 'application/octet-stream' if binary else 'application/json'})
            with self.opener.open(req, timeout=60) as response:
                result = json.load(response)
            payload = result.get('data', {})
            ok = (('code' not in result and isinstance(result.get('devices'), list)) or
                  (result.get('code') == 20000 and isinstance(payload, dict) and payload.get('ok', True) is True))
            if not ok:
                error_kind = str(payload.get('errorCode') or payload.get('error') or result.get('message') or 'request_failed')
            self.emit('request_end', label=label, client_id=request_id, ok=ok,
                      elapsed=round(time.monotonic()-started, 3), result=result)
        except (urllib.error.URLError, TimeoutError, ValueError, OSError) as exc:
            ok = False
            if isinstance(exc, urllib.error.HTTPError):
                error_kind = 'http_' + str(exc.code)
            elif isinstance(exc, TimeoutError) or isinstance(getattr(exc, 'reason', None), TimeoutError):
                error_kind = 'timeout'
            elif isinstance(exc, ValueError):
                error_kind = 'invalid_response'
            else:
                error_kind = 'network_error'
            # Do not log headers or request bodies (credentials / large binary).
            self.emit('request_end', label=label, client_id=request_id, ok=False,
                      elapsed=round(time.monotonic()-started, 3), error=str(exc))
        self.inflight = None
        if error_kind:
            self.errors[error_kind] += 1
            lower = error_kind.lower()
            if any(word in lower for word in ('offline', 'not_connected', 'not connected', '离线')):
                self.emit('device_offline', device=self.args.device, label=label,
                          message='终端离线；保留记录并继续独立步骤，不主动重连。')
            elif error_kind in ('http_401', 'http_403'):
                self.emit('authentication_failed', message='请检查 token 有效期和账号权限。')
        counters = self.stats.setdefault(self.stage, {'requests': 0, 'success': 0, 'failures': 0})
        counters['requests'] += 1
        counters['success' if ok else 'failures'] += 1
        self.requests += 1
        self.failures += not ok
        if delay:
            time.sleep(delay)
        return ok, result

    def command(self, name, params=None):
        return self.request(name, self.prefix+'/request', {'name': name, 'params': params or {}})

    def fixed(self, stage, rounds):
        self.stage = stage
        for number in range(1, rounds+1):
            self.round = number
            self.emit('round_start')
            for section_type, fields in PAGES:
                self.page(section_type, fields)
            self.emit('round_end')
        self.round = None

    def page(self, section_type, fields, delay=1):
        return self.request(section_type, self.prefix+'/view', {'mode': 'section', 'section': {
            'sectionId': 'memory-fixed-'+section_type, 'sectionType': section_type, 'fields': fields}}, delay=delay)

    def audio(self, stage):
        self.stage = stage
        for number in range(1, 3):
            self.round = number
            self.emit('round_start')
            self.request('pcm_4_seconds_start_stream_stop', self.prefix+'/audio/downlink', PCM,
                         binary=True, delay=2)
            self.emit('round_end')
        self.round = None

    def finish(self, status, exit_code):
        summary = dict(status=status, exit_code=exit_code, device=self.args.device,
                       elapsed_seconds=round(time.monotonic()-self.started, 2),
                       requests=self.requests, success=self.requests-self.failures,
                       failures=self.failures, skipped_dependent_requests=self.skipped,
                       unfinished_request=self.inflight, errors=dict(self.errors), stages=self.stats,
                       output=str(self.out.resolve()))
        (self.out / 'summary.json').write_text(
            json.dumps(summary, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        self.emit('summary', **summary)
        print(f"执行结束：{status}；完成请求 {self.requests}，成功 {self.requests-self.failures}，"
              f"失败 {self.failures}，依赖跳过 {self.skipped}。日志：{self.out.resolve()}", flush=True)


    def run(self):
        ok, result = self.request('devices', '/api/v1/sdui/agent/devices')
        if not ok:
            raise SystemExit('预检失败；没有开始诊断。')
        devices = result.get('data', result)
        if isinstance(devices, dict):
            devices = devices.get('devices', [])
        if not any(d.get('id') == self.args.device and d.get('online') for d in devices):
            self.emit('device_offline', device=self.args.device, message='预检离线；没有开始诊断。')
            raise SystemExit('目标终端离线；没有开始诊断，不自动重连。')
        ok, _ = self.command('system.volume.set', {'value': 0})
        if not ok:
            raise SystemExit('静音未确认；为避免外放，没有开始诊断。')
        self.stage = '1_baseline'
        self.wait(10)
        self.fixed('2_fixed', 3)
        self.stage = '3_new_characters'
        assert len(CHARACTERS) >= 80
        for offset in range(0, 80, 20):
            text = CHARACTERS[offset:offset+20]
            self.emit('character_batch', batch=offset//20+1, text=text, length=len(text))
            self.page('text_section', {'title': '内存测试', 'text': text}, delay=2)
        self.stage = '3_fixed_recheck'
        for section_type, fields in (PAGES[0], PAGES[4]):
            self.page(section_type, fields)
        self.stage = '4_reset'
        self.command('business.reset')
        self.stage = '4_recovery_idle'
        self.wait(35)
        self.audio('5_audio_recheck')
        self.stage = '5_final_idle'
        self.wait(35)
        self.emit('complete', requests=self.requests, failures=self.failures, volume=0)
        return int(self.failures > 0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--token-file', default=str(Path(__file__).resolve().parent.parent / '.local/agentnexus-token'))
    parser.add_argument('--base-url', default='http://172.16.8.127:8001')
    parser.add_argument('--device', default='1051DB3980E4')
    parser.add_argument('--output', default='logs/memory-diagnostic-'+dt.datetime.now().strftime('%Y%m%d-%H%M%S'))
    args = parser.parse_args()
    runner = Run(args)
    status, code = 'aborted', 1
    try:
        code = runner.run()
        status = 'completed' if code == 0 else 'completed_with_failures'
    except KeyboardInterrupt:
        status, code = 'interrupted', 130
        runner.emit('interrupted', failures=runner.failures)
    except SystemExit as exc:
        runner.emit('aborted', reason=str(exc))
    except Exception as exc:
        status = 'unexpected_error'
        runner.emit('unexpected_error', error=str(exc))
    finally:
        runner.finish(status, code)
        runner.logfile.close()
    return code

if __name__ == '__main__':
    raise SystemExit(main())
