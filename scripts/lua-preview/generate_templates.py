#!/usr/bin/env python3
"""Render the text/menu/metrics visual prototypes through the firmware bridge."""
import json
from PIL import Image
from render import render, ROOT

WEB = ROOT / 'src/main/resources/static/lua-doing'
CASES = {
    'text': {'type': 'custom.text', 'title': '你好', 'text': '今天是晴天\n温度 26°C\n可以出行'},
    'menu': {'type': 'custom.menu', 'title': 'MENU', 'item1': '天气', 'item2': '消息', 'item3': '返回', 'selected': 1},
    'metrics': {'type': 'custom.metrics', 'title': '室内温度', 'value': 26, 'unit': '°C', 'detail1': 'RH 48%', 'detail2': '更新 14:30'},
}


def main():
    source = (WEB / 'templates.lua').read_text()
    cases = dict(CASES)
    for selected in (2, 3):
        cases[f'menu-{selected}'] = {**CASES['menu'], 'selected': selected}
    cases['metrics-negative'] = {**CASES['metrics'], 'value': -12}
    cases['metrics-large'] = {**CASES['metrics'], 'value': 128, 'unit': 'ppm'}
    for name, body in cases.items():
        (WEB / f'{name}.json').write_text(json.dumps(body, ensure_ascii=False, indent=2) + '\n')
        report = render(source, body, WEB / f'{name}.png')
        (WEB / f'{name}-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
        if report['warnings']:
            raise RuntimeError(f'{name}: {report["warnings"]}')
    sheet = Image.new('RGB', (384, 128))
    for i, name in enumerate(CASES):
        with Image.open(WEB / f'{name}.png') as image:
            sheet.paste(image, (i * 128, 0))
    sheet.resize((1152, 384), Image.Resampling.NEAREST).save(WEB / 'templates-preview.png')
    print(json.dumps({'ok': True, 'cases': list(cases), 'warnings': 0}, ensure_ascii=False))


if __name__ == '__main__':
    main()
