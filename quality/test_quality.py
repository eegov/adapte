import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from check import checksum, inspect, save
from inputs import changes, diff_lines, MAIN
from report import coverage, detekt, lint, ratio


class QualityTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.xml = self.root / 'test.xml'

    def test_patch_includes_new_lines_only(self):
        patch_text = b'@@ -5 +5 @@ fun\n@@ -8,0 +9,2 @@\n@@ -12,2 +13,0 @@\n'
        self.assertEqual(diff_lines(patch_text), {5, 9, 10})

    def test_sizes_include_untracked_files_and_deletions(self):
        old = MAIN + 'Old.kt'
        new = MAIN + 'New.kt'
        (self.root / MAIN).mkdir(parents=True)
        (self.root / old).write_text('keep\n')
        (self.root / new).write_text('added\n')
        diff = f'diff --git a/{old} b/{old}\n--- a/{old}\n+++ b/{old}\n@@ -1,2 +0,0 @@\n'
        with patch('inputs.git', side_effect=[(old + '\0' + new).encode(), old.encode(), new.encode(), diff.encode()]):
            sizes, lines = changes(self.root, 'base')
        self.assertEqual(sizes, {old: (3, 1), new: (0, 1)})
        self.assertEqual(lines, {old: set(), new: {1}})

    def test_untracked_replacement_of_deleted_file(self):
        path = MAIN + 'Recreated.kt'
        (self.root / MAIN).mkdir(parents=True)
        (self.root / path).write_text('same\nnew\n')
        deletion = f'diff --git a/{path} b/{path}\n--- a/{path}\n+++ /dev/null\n'
        with patch('inputs.git', side_effect=[path.encode()] * 3 + [deletion.encode(), b'same\nold\nold\n']):
            sizes, lines = changes(self.root, 'base')
        self.assertEqual(sizes[path], (3, 2))
        self.assertEqual(lines[path], {2})

    def test_coverage_counts_executable_changes_only(self):
        save(self.xml, '<report><package name="p"><sourcefile name="A.kt">'
             '<line nr="2" ci="1"/><line nr="4" ci="0"/><line nr="5" ci="8"/>'
             '</sourcefile></package></report>')
        path = MAIN + 'p/A.kt'
        cov = coverage(self.xml, {path: {1, 2, 4}})
        self.assertEqual((cov['covered'], cov['total']), (2, 3))
        self.assertEqual((cov['changed_covered'], cov['changed_total']), (1, 2))
        self.assertEqual(cov['files'][path]['missed'], [4])
        self.assertNotIn('%', ratio(0, 0))

    def test_findings_omit_excerpts_and_messages(self):
        save(self.xml, '<issues><issue id="NewApi" severity="Error" message="private">'
             '<location file="App.kt" line="4"/></issue></issues>')
        self.assertEqual(list(lint(self.root, self.xml)), [
            dict(tool='Lint', path='App.kt', line=4, rule='NewApi', severity='Error')])
        save(self.xml, '<checkstyle><file name="App.kt"><error source="detekt.LongMethod" '
             'line="7" severity="warning" message="private"/></file></checkstyle>')
        self.assertEqual(list(detekt(self.root, self.xml)), [
            dict(tool='Detekt', path='App.kt', line=7, rule='LongMethod', severity='warning')])

    def test_detekt_uses_android_root_relative_paths(self):
        save(self.xml, '<checkstyle><file name="app/src/main/java/A.kt">'
             '<error source="detekt.CognitiveComplexMethod" line="80" severity="error" '
             'message="Cognitive Complexity (complexity: 94)."/></file></checkstyle>')
        [issue] = detekt(self.root, self.xml)
        self.assertEqual(issue['path'], MAIN + 'A.kt')
        self.assertEqual(issue['value'], 94)

    def test_status_rejects_stale_incomplete_and_modified_reports(self):
        md, state = self.root / 'review.md', self.root / 'review.json'
        current = {'inputs': 'a', 'base': 'b', 'head': 'c'}
        self.assertEqual(inspect(md, state, current), 'MISSING')
        save(md, 'report')
        save(state, '{}')
        self.assertEqual(inspect(md, state, current), 'INCOMPLETE')
        payload = dict(status='complete', snapshot=current, findings=[], sizes={},
                       coverage={'covered': 1}, tests={'tests': 1},
                       markdown=hashlib.sha256(b'report').hexdigest())
        payload['checksum'] = checksum(payload)
        save(state, json.dumps(payload))
        self.assertEqual(inspect(md, state, current), 'CURRENT')
        save(state, json.dumps(dict(payload, coverage={'covered': 2})))
        self.assertEqual(inspect(md, state, current), 'STALE')
        save(state, json.dumps(payload))
        for field in current:
            self.assertEqual(inspect(md, state, {**current, field: 'other'}), 'STALE')
        save(md, 'another report')
        self.assertEqual(inspect(md, state, current), 'STALE')
