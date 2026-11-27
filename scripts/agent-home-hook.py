#!/usr/bin/env python3
"""Send normalized external Agent lifecycle events without putting status work into the LLM.

Delivery is fire-and-forget by default: the hook hands the event to a detached
process and returns immediately, so an unreachable platform never makes the
client's turn wait. Set ANX_HOME_SYNC=1 to deliver in-process (debugging); set
ANX_HOME_LOG to a file path to append one outcome line per event.
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request


class _Parser(argparse.ArgumentParser):
    """Hook protocols read exit code 2 as a blocking decision; never let argparse use it."""
    def error(self, message):
        raise ValueError(message)


def parse(argv):
    parser = _Parser(description=__doc__)
    parser.add_argument('--state', required=True, choices=['started', 'completed', 'failed', 'interrupted'])
    parser.add_argument('--session-id', required=True)
    parser.add_argument('--turn-id', required=True)
    parser.add_argument('--started-at', required=True, type=int, help='Unix milliseconds; keep identical for the whole turn')
    parser.add_argument('--text')
    parser.add_argument('--deliver-here', action='store_true', help=argparse.SUPPRESS)
    return parser.parse_args(argv)


def configuration():
    base = os.environ.get('ANX_HOME_BASE_URL', '').rstrip('/')
    token = os.environ.get('ANX_HOME_TOKEN', '')
    device = os.environ.get('ANX_HOME_DEVICE', '')
    if not base or not token or not device:
        raise ValueError('Set ANX_HOME_BASE_URL, ANX_HOME_TOKEN, ANX_HOME_DEVICE')
    return base, token, device


def note(message):
    print(message, file=sys.stderr)
    target = os.environ.get('ANX_HOME_LOG', '')
    if target:
        try:
            with open(target, 'a', encoding='utf-8') as log:
                log.write(message + '\n')
        except OSError:
            pass


ATTEMPTS = 3
RETRY_DELAY_SECONDS = 2
TRANSIENT_STATUS = {502, 503, 504}


def deliver(args):
    base, token, device = configuration()
    body = dict(deviceId=device, sessionId=args.session_id, turnId=args.turn_id,
                startedAt=args.started_at, state=args.state)
    if args.text is not None:
        body['text'] = args.text
    request = urllib.request.Request(base + '/api/v1/sdui/agent/home/execution',
                                     data=json.dumps(body).encode(), method='POST',
                                     headers={'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token})
    for attempt in range(1, ATTEMPTS + 1):
        try:
            with urllib.request.urlopen(request, timeout=15) as response:
                result = json.load(response)
        except urllib.error.HTTPError as error:
            detail = ''
            try:
                payload = json.load(error)
                detail = payload.get('reason') or payload.get('error') or ''
            except (ValueError, OSError):
                pass
            if error.code in TRANSIENT_STATUS and attempt < ATTEMPTS:
                # A gateway blip must not leave the terminal stuck in "doing".
                time.sleep(RETRY_DELAY_SECONDS)
                continue
            note(f'{args.state} {args.turn_id}: rejected HTTP {error.code} {detail}'.rstrip())
            return
        except (urllib.error.URLError, TimeoutError) as error:
            if attempt < ATTEMPTS:
                time.sleep(RETRY_DELAY_SECONDS)
                continue
            # Status feedback is best effort and must not block the user's actual Agent task.
            note(f'{args.state} {args.turn_id}: unavailable ({error})')
            return
        except ValueError as error:
            note(f'{args.state} {args.turn_id}: invalid response ({error})')
            return
        if result.get('ok') is False:
            note(f'{args.state} {args.turn_id}: rejected ({result.get("reason") or result.get("error")})')
            return
        detail = f'displayed={bool(result.get("displayed"))}'
        if result.get('reason'):
            detail += f' reason={result.get("reason")}'
        note(f'{args.state} {args.turn_id}: {detail}')
        return


def launch(argv):
    """Detach the delivery so the hook returns while the HTTP wait happens off-thread."""
    options = dict(stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, close_fds=True)
    if os.name == 'nt':
        options['creationflags'] = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP
    else:
        options['start_new_session'] = True
    subprocess.Popen([sys.executable, os.path.abspath(__file__), '--deliver-here', *argv], **options)


def main(argv=None):
    raw = list(sys.argv[1:] if argv is None else argv)
    try:
        args = parse(raw)
        configuration()
    except SystemExit:
        return 0
    except ValueError:
        # A misconfigured hook must stay non-blocking: report and carry on.
        note('Home hook configuration is incomplete; status feedback is skipped.')
        return 0
    if args.deliver_here or os.environ.get('ANX_HOME_SYNC') == '1':
        deliver(args)
        return 0
    try:
        launch(raw)
    except OSError:
        deliver(args)
    return 0


if __name__ == '__main__':
    sys.exit(main())
