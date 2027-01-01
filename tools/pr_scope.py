#!/usr/bin/env python3
"""Says what a branch changes: each file with its lines added and taken away, and the PRD boxes it ticks.

Usage: tools/pr_scope.py [--base main]
  --base  what the branch left from, main if not given
Counts what is committed since the branch left the base. A box counts if its line in docs/plans/*.md was [ ] there and is [x] now.
One pull request does one requirement, so none or more than one gets a warning. It still ends with 0: work on tools ticks no box.
"""
import argparse
import os
import re
import subprocess
import sys

PLANS = 'docs/plans/'
BOX = re.compile(r'^\s*- \[([ xX])\] (?:\*\*([A-Z]\d+\.\d+)\b)?(.*)$', re.MULTILINE)


def git(*args):
    done = subprocess.run(['git', *args], capture_output=True, text=True, encoding='utf-8')
    if done.returncode:
        sys.exit(f'git {" ".join(args)}: {done.stderr.strip()}')
    return done.stdout


def changes(start):
    """Lines added, lines taken away and path of each file. A file that is not text has ? for both."""
    listed = git('diff', '--numstat', '--no-renames', '-z', start, 'HEAD').split('\0')[:-1]
    return [tuple(entry.replace('-\t-\t', '?\t?\t').split('\t', 2)) for entry in listed]


def boxes(text):
    """Each box by its ID, or by its words if it has none, and whether it is ticked."""
    return {name or words.strip(): mark != ' ' for mark, name, words in BOX.findall(text)}


def ticked(start, files):
    out = []
    for added, _, path in files:
        if not (path.startswith(PLANS) and path.endswith('.md') and path.count('/') == 2):
            continue
        # a plan that is new or gone has no box that changed
        if not all(git('ls-tree', '--name-only', commit, '--', path) for commit in (start, 'HEAD')):
            continue
        before, after = (boxes(git('show', f'{commit}:{path}')) for commit in (start, 'HEAD'))
        out += [(path, name) for name, done in after.items() if done and before.get(name) is False]
    return out


def main():
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument('--base', default='main', help='what the branch left from (main)')
    want = ask.parse_args()
    os.chdir(git('rev-parse', '--show-toplevel').strip())
    start = git('merge-base', want.base, 'HEAD').strip()
    files = changes(start)
    added, taken = (sum(int(f[i]) for f in files if f[i] != '?') for i in (0, 1))
    print(f'{len(files)} files, +{added} -{taken}')
    for plus, minus, path in files:
        print(f'  +{plus:<5} -{minus:<5} {path}')
    found = ticked(start, files)
    print('Ticked PRD boxes:')
    for path, name in found:
        print(f'  {path}: {name}')
    if not found:
        print('WARNING: no PRD box was ticked. Fine for work on tools or texts, not for a requirement.')
    elif len(found) > 1:
        print(f'WARNING: {len(found)} PRD boxes were ticked. One pull request does one requirement.')


if __name__ == '__main__':
    main()
