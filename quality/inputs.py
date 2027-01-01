"""Identify the exact Android sources reviewed, including local edits."""
import difflib
import hashlib
import re
import subprocess
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
PROJECT = 'V2rayNG'
SRC = f'{PROJECT}/app/src/'
MAIN = SRC + 'main/java/'


def git(repo, *args):
    return subprocess.check_output(['git', *args], cwd=repo)


def resolve(repo, ref):
    return git(repo, 'rev-parse', '--verify', '--end-of-options', ref + '^{commit}').decode().strip()


def names(data):
    return set(data.decode().rstrip('\0').split('\0')) - {''}


def files(repo):
    paths = names(git(repo, 'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', PROJECT))
    return {p for p in paths if (repo / p).is_file()}


def fingerprint(repo):
    digest = hashlib.sha256()
    paths = {p: repo / p for p in files(repo)}
    paths['libv2ray.aar'] = repo / PROJECT / 'app/libs/libv2ray.aar'
    for tool in TOOLS.iterdir():
        if tool.suffix in {'.py', '.gradle', '.yml'}:
            paths['quality/' + tool.name] = tool
    for name, path in sorted(paths.items()):
        digest.update(name.encode() + b'\0')
        with path.open('rb') as stream:
            digest.update(hashlib.file_digest(stream, 'sha256').digest())
    return digest.hexdigest()


def diff_lines(patch):
    lines = set()
    for start, count in re.findall(rb'^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@', patch, re.M):
        lines.update(range(int(start), int(start) + int(count or 1)))
    return lines


def changes(repo, base):
    current = files(repo)
    previous = names(git(repo, 'ls-tree', '-r', '-z', '--name-only', base, '--', SRC))
    untracked = names(git(repo, 'ls-files', '-z', '--others', '--exclude-standard', '--', SRC))
    patch = git(repo, '-c', 'core.quotePath=false', 'diff', '--no-ext-diff', '--no-textconv',
                '--no-renames', '--dst-prefix=b/', '-U0', base, '--', SRC)
    modified = {}
    for section in re.split(rb'^diff --git ', patch, flags=re.M):
        destination = re.search(rb'^\+\+\+ b/([^\t\n]+)', section, re.M)
        if destination:
            modified[destination[1].decode()] = section
    sizes, added = {}, {}
    for path in sorted(p for p in current if p.startswith(SRC)):
        changed = path in modified or path not in previous or path in untracked
        production = path.startswith(MAIN) and path.endswith('.kt')
        if not production and not changed:
            continue
        lines = (repo / path).read_bytes().splitlines()
        count = len(lines)
        if path in previous and path in untracked:
            # Git reports only the deletion when a branch removes a file and an editor recreates it.
            old = git(repo, 'show', base + ':' + path).splitlines()
            matcher = difflib.SequenceMatcher(None, old, lines, autojunk=False)
            added[path] = {n for op, _, _, start, end in matcher.get_opcodes() if op != 'equal'
                           for n in range(start + 1, end + 1)}
            if production:
                sizes[path] = (len(old), count)
            continue
        if changed:
            if path in previous:
                added[path] = diff_lines(modified[path])
            else:
                added[path] = set(range(1, count + 1))
        if production:
            before = count
            if changed:
                removed = re.findall(rb'^@@ -\d+(?:,(\d+))? \+', modified.get(path, b''), re.M)
                before = count - len(added[path]) + sum(int(n or 1) for n in removed)
            sizes[path] = (before, count)
    return sizes, added
