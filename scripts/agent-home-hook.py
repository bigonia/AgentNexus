#!/usr/bin/env python3
"""Send normalized external Agent lifecycle events without putting status work into the LLM."""
import argparse
import json
import os
import sys
import urllib.error
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--state', required=True, choices=['started', 'completed', 'failed', 'interrupted'])
    parser.add_argument('--session-id', required=True)
    parser.add_argument('--turn-id', required=True)
    parser.add_argument('--started-at', required=True, type=int, help='Unix milliseconds; keep identical for the whole turn')
    parser.add_argument('--text')
    args = parser.parse_args()
    base = os.environ.get('ANX_HOME_BASE_URL', '').rstrip('/')
    token = os.environ.get('ANX_HOME_TOKEN', '')
    device = os.environ.get('ANX_HOME_DEVICE', '')
    if not base or not token or not device:
        parser.error('Set ANX_HOME_BASE_URL, ANX_HOME_TOKEN, ANX_HOME_DEVICE')
    body = dict(deviceId=device, sessionId=args.session_id, turnId=args.turn_id,
                startedAt=args.started_at, state=args.state)
    if args.text is not None:
        body['text'] = args.text
    request = urllib.request.Request(base + '/api/v1/sdui/agent/home/execution',
                                     data=json.dumps(body).encode(), method='POST',
                                     headers={'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token})
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            result = json.load(response)
        if result.get('ok') is False:
            print('Home feedback was rejected; check device readiness and execution permission.', file=sys.stderr)
    except (urllib.error.URLError, TimeoutError, ValueError):
        # Status feedback is best effort and must not block the user's actual Agent task.
        print('Home feedback unavailable; Agent execution continues.', file=sys.stderr)


if __name__ == '__main__':
    main()
