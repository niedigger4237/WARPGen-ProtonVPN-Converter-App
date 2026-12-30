"""Allowlisted test summaries for the emulator job."""
import os
import re
import statistics
from pathlib import Path

root = Path(os.environ['RUNNER_TEMP'])
raw = (root / 'instrument.txt').read_text()
for line in raw.splitlines():
    if re.fullmatch(r'OK \(\d+ tests\)|Tests run: \d+,\s+Failures: \d+', line.strip()):
        print('::notice title=Device::' + line.strip())
    if re.search(r'^\d+\) \w+\(com\.niefigger\.', line):
        print('::error title=Test::' + line.split('(')[0])
    for frame in re.findall(r'\b(\w+\.kt:\d+)\)', line)[:1]:
        if frame.startswith(('RegistrationDevice', 'Warp', 'Dpi', 'Masque')):
            print('::notice title=Test::' + frame)
    name = re.match(r'^(?:Caused by: )?([a-zA-Z.]+(?:Error|Exception))', line)
    if name:
        print('::notice title=Test::' + name[1])

lines = (root / 'wg157.txt').read_text().splitlines()
versions = set()
success = {}
errors = set()
for line in lines:
    fields = dict(re.findall(r'\b(\w+)=([a-zA-Z0-9./_-]+)', line))
    if 'okhttp' in fields:
        versions.add(tuple(fields.get(k, '?') for k in ('okhttp', 'android_api', 'default_tls_provider')))
    if 'stage' not in fields:
        continue
    if 'code' in fields:
        errors.add('/'.join(fields.get(k, '?') for k in ('case', 'stage', 'phase', 'code')))
    elif fields.get('case') == 'OK':
        success.setdefault(fields['stage'], []).append(fields)
print(f"::notice title=Transport::{sorted(versions)}")
print(f"::notice title=Transport::{sorted(errors)}")
for stage, items in sorted(success.items()):
    protocols = sorted(set((f.get('api_http'), f.get('tls')) for f in items))
    print(f"::notice title=Transport::{stage} {protocols}")
    stats = {k: statistics.median(int(it[k]) for it in items if k in it)
             for k in ('elapsed_ms', 'tls_us', 'connect_us', 'headers_us', 'read_us', 'received_bytes')
             if any(k in it for it in items)}
    print(f"::notice title=Transport::{stage} n={len(items)} {stats}")
if 'OK (' in raw:
    expected = '4.12.0' if os.environ['REGISTRATION_STACK'] in ('ok4', 'hub') else '5.1.0'
    if len(versions) != 1 or next(iter(versions))[0] != expected:
        raise ValueError('Unexpected Android HTTP library')
    if {k: len(v) for k, v in success.items()} != {'GET': 6, 'POST': 6, 'PATCH': 3}:
        raise ValueError('Incomplete successful registration metrics')
