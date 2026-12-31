"""Run the advisory checks or verify an existing report before review."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

from inputs import PROJECT, TOOLS, fingerprint, git, resolve
from report import collect, markdown


def snapshot(repo, ref):
    head = resolve(repo, 'HEAD')
    target = resolve(repo, ref)
    base = git(repo, 'merge-base', target, head).decode().strip()
    return dict(head=head, base=base, target=target, inputs=fingerprint(repo))


def gradle(repo, offline):
    wrapper = ['gradlew.bat'] if os.name == 'nt' else ['bash', './gradlew']
    if os.name == 'nt':
        wrapper[0] = str(repo / PROJECT / wrapper[0])
    args = ['--max-workers=1', '--continue', '--console=plain', '-Pandroid.overridePathCheck=true',
            '-PABI_FILTERS=arm64-v8a', '-I', str(TOOLS / 'quality.init.gradle')]
    if offline:
        args.append('--offline')
    subprocess.run(wrapper + args + [':app:detektPlaystoreDebug', ':app:lintPlaystoreDebug',
                   ':app:createPlaystoreDebugUnitTestCoverageReport'], cwd=repo / PROJECT, check=True)


def save(path, content):
    tmp = path.with_suffix('.tmp')
    tmp.write_text(content, encoding='utf-8', newline='\n')
    tmp.replace(path)


def checksum(payload):
    return hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


def inspect(report, state, current):
    if not state.exists() or not report.exists():
        return 'MISSING'
    saved = json.loads(state.read_text(encoding='utf-8'))
    if saved.get('status') != 'complete':
        return 'INCOMPLETE'
    expected = saved.pop('checksum', None)
    if expected != checksum(saved) or not {'findings', 'sizes', 'coverage', 'tests'} <= saved.keys():
        return 'STALE'
    if saved['snapshot'] != current or saved['markdown'] != hashlib.sha256(report.read_bytes()).hexdigest():
        return 'STALE'
    return 'CURRENT'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=TOOLS.parent)
    parser.add_argument('--base', default='origin/dev', help='target branch or commit')
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--status', action='store_true', help='read-only freshness check')
    args = parser.parse_args()
    repo = args.repo.resolve()
    out = repo / PROJECT / 'app/build/reports/quality'
    report, state = out / 'review.md', out / 'review.json'
    if args.status:
        status = inspect(report, state, snapshot(repo, args.base))
        print(status, report)
        return 0 if status == 'CURRENT' else 1

    out.mkdir(parents=True, exist_ok=True)
    save(state, json.dumps({'status': 'incomplete'}))
    save(report, '# Incomplete quality run\n\nCheck the Gradle and analysis logs before reviewing.\n')
    current = snapshot(repo, args.base)
    gradle(repo, args.offline)
    data = collect(repo, current['base'])
    if snapshot(repo, args.base) != current:
        raise RuntimeError('Sources, configuration or revision changed during analysis. Run again.')
    timestamp = datetime.datetime.now(datetime.UTC).isoformat(timespec='seconds')
    body = markdown(data, current, timestamp)
    save(report, body)
    payload = dict(status='complete', timestamp=timestamp, snapshot=current,
                   markdown=hashlib.sha256(body.encode()).hexdigest(), **data)
    save(state, json.dumps(dict(checksum=checksum(payload), **payload), indent=2))
    print(report)
    print('\n'.join(body.splitlines()[:12]))
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError, ET.ParseError) as error:
        print(f'Quality report unavailable: {error}', file=sys.stderr)
        sys.exit(2)
