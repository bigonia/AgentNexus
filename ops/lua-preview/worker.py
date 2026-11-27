#!/usr/bin/env python3
"""One container request; no network or platform credentials. Protocol v1."""
import base64, hashlib, json, pathlib, subprocess, sys, tempfile
from PIL import Image
ROOT = pathlib.Path(__file__).resolve().parents[2]

def main():
    raw = sys.stdin.buffer.read(262145)
    if len(raw) > 262144:
        raise ValueError('preview_request_too_large')
    request = json.loads(raw)
    source = request['source'].encode('utf-8')
    if not 0 < len(source) <= 65536 or b'\0' in source:
        raise ValueError('invalid_source')
    cases = request['cases']
    if not isinstance(cases, list) or not 1 <= len(cases) <= 4:
        raise ValueError('invalid_cases')
    results = []
    with tempfile.TemporaryDirectory() as directory:
        tmp = pathlib.Path(directory)
        (tmp / 'source.lua').write_bytes(source)
        for case in cases:
            body = dict(case['fields'])
            body['type'] = case['sectionType']
            (tmp / 'body.json').write_text(json.dumps(body, ensure_ascii=False), encoding='utf-8')
            result = subprocess.run([str(ROOT / 'target/lua-preview/build/lua-preview'),
                str(tmp / 'source.lua'), str(tmp / 'body.json'), str(tmp / 'image.ppm')],
                capture_output=True, timeout=2, text=True)
            item = {'caseId': case['id'], 'sectionType': case['sectionType']}
            if result.returncode:
                item.update(publishable=False, error='render_failed', reason=result.stderr[-2000:])
            else:
                Image.open(tmp / 'image.ppm').save(tmp / 'image.png')
                report = json.loads(result.stdout)
                warnings = [v for v in report['labels'] if v['overflow'] or v['missingGlyphs']]
                item.update(publishable=not warnings, diagnostics=warnings, report=report,
                    png=base64.b64encode((tmp / 'image.png').read_bytes()).decode())
            results.append(item)
    print(json.dumps({'protocolVersion': 1, 'sourceSha256': hashlib.sha256(source).hexdigest(),
        'profileSha256': hashlib.sha256((ROOT / 'ops/lua-preview/profile.json').read_bytes()).hexdigest(),
        'cases': results}, ensure_ascii=False))

if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, TypeError, subprocess.TimeoutExpired) as error:
        print(json.dumps({'error': 'worker_failed', 'reason': str(error)[:2000]}))
        sys.exit(1)
