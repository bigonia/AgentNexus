#!/usr/bin/env python3
"""Render Doing samples with the firmware bridge, including an animated GIF."""
import json
from pathlib import Path
from PIL import Image
from render import render, ROOT

WEB = ROOT / 'src/main/resources/static/lua-doing'


def main():
    source = (WEB / 'doing.lua').read_text()
    frames_dir = ROOT / 'target/lua-preview/doing-frames'
    frames_dir.mkdir(parents=True, exist_ok=True)
    manifest = {'renderer': 'firmware Lua bridge / LVGL 9.4.0', 'size': [128, 128],
                'cycleMs': 1600, 'frameMs': 80, 'cases': {}}
    for name, text in [('thinking', 'Thinking'), ('loading', 'Loading'), ('long', '正在思考')]:
        body = {'type': 'custom.doing', 'text': text}
        (WEB / f'{name}.json').write_text(json.dumps(body, ensure_ascii=False, indent=2) + '\n')
        frames = []
        report = None
        for tick in range(0, 1600, 80):
            output = frames_dir / f'{name}-{tick:04}.png'
            report = render(source, body, output, tick)
            if report['warnings']:
                raise RuntimeError(f'{name}: {report["warnings"]}')
            with Image.open(output) as image:
                frames.append(image.convert('RGB').copy())
        # One fixed palette prevents GIF palette changes from creating flicker.
        palette = Image.new('RGB', (128 * len(frames), 128))
        for i, frame in enumerate(frames):
            palette.paste(frame, (128 * i, 0))
        palette = palette.quantize(colors=128)
        indexed = [frame.quantize(palette=palette, dither=Image.Dither.NONE) for frame in frames]
        indexed[0].save(WEB / f'{name}.gif', save_all=True, append_images=indexed[1:],
                        duration=80, loop=0, disposal=2, optimize=False)
        frames[10].save(WEB / f'{name}.png')
        (WEB / f'{name}-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
        manifest['cases'][name] = {'body': body, 'animation': f'{name}.gif', 'still': f'{name}.png'}
    manifest['sourceSha256'] = report['sourceSha256']
    (WEB / 'preview.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({'ok': True, 'cases': list(manifest['cases']), 'warnings': 0}, ensure_ascii=False))


if __name__ == '__main__':
    main()
