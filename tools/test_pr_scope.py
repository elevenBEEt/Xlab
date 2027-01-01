#!/usr/bin/env python3
"""Run with: python3 tools/test_pr_scope.py"""
import os
import subprocess
import sys
import tempfile
import unittest

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'pr_scope.py')
PLAN = 'docs/plans/a-prd.md'
OPEN = '- [ ] **R1.1 One:** words\n- [ ] **R1.2 Two:** words\n- [x] **R1.3 Three:** words\n'


def ticked(text, *ids):
    for i in ids:
        text = text.replace(f'- [ ] **{i} ', f'- [x] **{i} ')
    return text


class PrScope(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = folder.name
        self.git('init', '-b', 'main')
        self.write(PLAN, OPEN)
        self.write('gone.txt', 'a\nb\n')
        self.write('kept.txt', 'a\nb\nc\n')
        self.commit()
        self.git('checkout', '-b', 'work')

    def git(self, *args):
        subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false', *args], cwd=self.root, check=True, capture_output=True)

    def write(self, path, data):
        full = os.path.join(self.root, path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, 'wb') as f:
            f.write(data if isinstance(data, bytes) else data.encode())

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '--allow-empty', '-m', 'x')

    def run_it(self, *args, code=0):
        self.commit()
        done = subprocess.run([sys.executable, SCRIPT, *args], cwd=self.root, capture_output=True, text=True)
        self.assertEqual(code, done.returncode, done.stdout + done.stderr)
        self.assertNotIn('Traceback', done.stderr)
        return done.stdout + done.stderr

    def test_no_box_ticked_warns(self):
        self.write(PLAN, OPEN + 'more\n')
        said = self.run_it()
        self.assertIn('WARNING: no PRD box', said)

    def test_one_box_ticked_is_quiet(self):
        self.write(PLAN, ticked(OPEN, 'R1.2'))
        said = self.run_it()
        self.assertIn(f'{PLAN}: R1.2', said)
        self.assertNotIn('R1.1', said)
        self.assertNotIn('R1.3', said)
        self.assertNotIn('WARNING', said)

    def test_two_boxes_in_two_plans_warn(self):
        self.write('docs/plans/b-prd.md', '- [ ] **E1.1 Other:**\n')
        self.commit()
        self.git('branch', '-f', 'main')
        self.write(PLAN, ticked(OPEN, 'R1.1'))
        self.write('docs/plans/b-prd.md', '- [X] **E1.1 Other, said anew:**\n')
        said = self.run_it()
        self.assertIn('WARNING: 2 PRD boxes', said)
        self.assertIn('R1.1', said)
        self.assertIn('E1.1', said)

    def test_a_box_that_was_not_open_before_is_not_counted(self):
        self.write(PLAN, OPEN + '- [x] **R1.4 Born ticked:**\n')
        self.write('docs/notes.md', '- [x] **R1.1 not a plan:**\n')
        self.assertIn('WARNING: no PRD box', self.run_it())

    def test_only_plans_count(self):
        others = ('docs/notes.md', 'docs/other/d.md', 'docs/plans/old/b.md', 'docs/plans/c.txt')
        for path in others:
            self.write(path, OPEN)
        self.commit()
        self.git('branch', '-f', 'main')
        for path in others:
            self.write(path, ticked(OPEN, 'R1.1'))
        self.assertIn('WARNING: no PRD box', self.run_it())

    def test_a_moved_file_and_from_a_folder_inside(self):
        self.git('mv', 'kept.txt', 'docs/moved.txt')
        self.write(PLAN, ticked(OPEN, 'R1.1'))
        self.commit()
        done = subprocess.run([sys.executable, SCRIPT], cwd=os.path.join(self.root, 'docs'), capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn(f'{PLAN}: R1.1', done.stdout)
        rows = [line.split(None, 2) for line in done.stdout.splitlines() if line.startswith('  +')]
        self.assertIn(['+3', '-0', 'docs/moved.txt'], rows)
        self.assertIn(['+0', '-3', 'kept.txt'], rows)

    def test_lines_added_and_taken_of_each_file(self):
        self.write('kept.txt', 'a\nB\nc\nd\n')
        self.write('new né.txt', '1\n2\n3\n')
        self.write('pic.bin', b'\0\1\2')
        os.remove(os.path.join(self.root, 'gone.txt'))
        said = self.run_it()
        rows = [line.split(None, 2) for line in said.splitlines() if line.startswith('  +')]
        self.assertEqual([['+0', '-2', 'gone.txt'], ['+2', '-1', 'kept.txt'], ['+3', '-0', 'new né.txt'], ['+?', '-?', 'pic.bin']], rows)
        self.assertIn('4 files, +5 -3', said)

    def test_only_what_the_branch_did_and_another_base(self):
        self.write(PLAN, ticked(OPEN, 'R1.1'))
        self.commit()
        self.git('checkout', 'main')
        self.write('theirs.txt', 'x\n')
        self.commit()
        self.git('checkout', 'work')
        said = self.run_it()
        self.assertNotIn('theirs.txt', said)
        self.assertIn('R1.1', said)
        self.git('branch', '-m', 'main', 'trunk')
        self.assertIn('R1.1', self.run_it('--base', 'trunk'))
        self.assertIn('main', self.run_it(code=1))

    def test_help(self):
        self.assertIn('--base', self.run_it('--help'))


if __name__ == '__main__':
    unittest.main()
