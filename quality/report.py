"""Summarize only identifiers, locations and counts. Keep source excerpts local."""
from collections import Counter
import re
from pathlib import Path
import xml.etree.ElementTree as ET

from inputs import MAIN, PROJECT, changes

VARIANT = 'playstoreDebug'
COROUTINE_RULES = {'GlobalCoroutineUsage', 'SleepInsteadOfDelay', 'SuspendFunSwallowedCancellation',
                   'SuspendFunInFinallySection', 'SuspendFunWithFlowReturnType'}


def relative(repo, name):
    path = Path(name)
    if path.is_absolute():
        try:
            return path.relative_to(repo).as_posix()
        except ValueError:
            return path.name
    if path.parts and path.parts[0] == 'app':
        return PROJECT + '/' + path.as_posix()
    return path.as_posix()


def lint(repo, xml):
    for issue in ET.parse(xml).iter('issue'):
        loc = issue.find('location')
        path = relative(repo, loc.get('file', '')) if loc is not None else ''
        line = int(loc.get('line', 0)) if loc is not None else 0
        yield dict(tool='Lint', path=path, line=line, rule=issue.attrib['id'], severity=issue.attrib['severity'])


def detekt(repo, xml):
    for source in ET.parse(xml).iter('file'):
        path = relative(repo, source.attrib['name'])
        for error in source.iter('error'):
            rule = error.attrib['source'].split('.')[-1]
            item = dict(tool='Detekt', path=path, line=int(error.attrib['line']),
                        rule=rule, severity=error.attrib['severity'])
            metric = re.search(r'\((?:complexity: )?(\d+)\)', error.get('message', ''))
            if metric and rule in ('LongMethod', 'CognitiveComplexMethod', 'CyclomaticComplexMethod'):
                item['value'] = int(metric[1])
            yield item


def coverage(xml, added):
    covered, total, changed_covered, changed_total = 0, 0, 0, 0
    by_file = {}
    for package in ET.parse(xml).iter('package'):
        for source in package.findall('sourcefile'):
            path = MAIN + package.attrib['name'] + '/' + source.attrib['name']
            hit, missed = [], []
            for line in source.findall('line'):
                nr = int(line.attrib['nr'])
                executed = int(line.attrib['ci']) > 0
                total += 1
                covered += executed
                if nr in added.get(path, ()):
                    (hit if executed else missed).append(nr)
            if hit or missed:
                by_file[path] = dict(hit=len(hit), missed=missed)
                changed_covered += len(hit)
                changed_total += len(hit) + len(missed)
    if total == 0:
        raise ValueError('Empty coverage report')
    return dict(covered=covered, total=total, changed_covered=changed_covered,
                changed_total=changed_total, files=by_file)


def tests(directory):
    counts = Counter()
    for xml in directory.glob('TEST-*.xml'):
        suite = ET.parse(xml).getroot()
        for key in ('tests', 'failures', 'errors', 'skipped'):
            counts[key] += int(suite.attrib[key])
    if not counts['tests']:
        raise ValueError('No unit test results')
    return dict(counts)


def collect(repo, base):
    build = repo / PROJECT / 'app/build'
    reports = build / 'reports'
    sizes, added = changes(repo, base)
    detekt_xml = reports / 'detekt/playstoreDebug.xml'
    coverage_xml = reports / 'coverage/test/playstore/debug/report.xml'
    findings = list(lint(repo, reports / f'lint-results-{VARIANT}.xml'))
    findings.extend(detekt(repo, detekt_xml))
    for item in findings:
        path = item['path']
        item['scope'] = ('line' if item['line'] in added.get(path, ()) else
                         'file' if path in added else 'other')
    return dict(findings=findings, sizes=sizes, coverage=coverage(coverage_xml, added),
                tests=tests(build / 'test-results/testPlaystoreDebugUnitTest'))


def ratio(hit, total):
    return f'{hit}/{total} ({hit/total:.1%})' if total else 'no mapped executable lines'


def short(path):
    return re.sub(r'[^a-zA-Z0-9._/-]', '_', path.removeprefix(MAIN + 'com/v2ray/ang/'))


def markdown(data, current, timestamp):
    items, cov, tests = data['findings'], data['coverage'], data['tests']
    scope = Counter(x['scope'] for x in items)
    tools = Counter(x['tool'] for x in items)
    errors = sum(x['tool'] == 'Lint' and x['severity'] in ('Fatal', 'Error') for x in items)
    rows = [
        '# Adapté quality report', '',
        f"Advisory · Play Store debug · {timestamp}",
        f"Base `{current['base'][:12]}` to `{current['head'][:12]}` including local Android changes.", '',
        f"- Lint found {tools['Lint']} issues including {errors} errors.",
        f"- Detekt found {tools['Detekt']} issues.",
        f"- {scope['line']} findings point at added lines. {scope['file']} more are in touched files.",
        f"- JVM ran {tests['tests']} cases including {tests['skipped']} skipped. "
        f"{tests['failures']} failures, {tests['errors']} errors.",
        f"- JaCoCo line coverage is {ratio(cov['covered'], cov['total'])}.",
        f"- Coverage on added executable lines is {ratio(cov['changed_covered'], cov['changed_total'])}.",
        '', 'A location in the diff does not prove a new defect. Check the surrounding declaration.',
        'Unmapped lines and files are excluded from coverage. See review.json for every location.',
        '', '## Large Kotlin files', '',
    ]
    large = sorted(((n, p, old) for p, (old, n) in data['sizes'].items() if n >= 500), reverse=True)
    for n, path, old in large:
        if n != old or n >= 800:
            rows.append(f'- {short(path)}  {old} -> {n} lines ({n-old:+})')
    rows.extend(['', '## Highest complexity in touched files', ''])
    for rule in ('CognitiveComplexMethod', 'CyclomaticComplexMethod', 'LongMethod'):
        values = [x for x in items if x['rule'] == rule and 'value' in x and x['scope'] != 'other']
        for item in sorted(values, key=lambda x: -x['value'])[:5]:
            rows.append(f"- {rule} {item['value']} · {short(item['path'])} line {item['line']}")
    rows.extend(['', '## Uncovered changes', ''])
    for path, stats in sorted(cov['files'].items(), key=lambda pair: -len(pair[1]['missed'])):
        missed = stats['missed']
        if missed:
            rows.append(f"- {short(path)}  {len(missed)} missed, first at line {min(missed)}")
    for title, subset in [
        ('Lint errors', [x for x in items if x['tool'] == 'Lint' and x['severity'] in ('Error', 'Fatal')]),
        ('Coroutine checks across the app', [x for x in items if x['rule'] in COROUTINE_RULES]),
        ('Findings on added lines', [x for x in items if x['scope'] == 'line']),
        ('Other findings in touched files', [x for x in items if x['scope'] == 'file']),
    ]:
        rows.extend(['', '## ' + title, ''])
        groups = {}
        for x in subset:
            groups.setdefault((x['tool'], x['rule'], x['path']), []).append(x['line'])
        for (tool, rule, path), locations in sorted(groups.items()):
            numbers = ', '.join(map(str, sorted(set(locations))))
            rows.append(f'- {tool} {short(rule)} · {short(path)} ({numbers})')
        if not groups:
            rows.append('None.')
    return '\n'.join(rows) + '\n'
