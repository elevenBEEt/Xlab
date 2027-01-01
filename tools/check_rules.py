#!/usr/bin/env python3
"""Checks the code of the app against those Hard Rules in CLAUDE.md that a script can see.

Usage: tools/check_rules.py [--diff] [--base main]
  --diff  only files that this branch added or changed since it left the base (committed changes pick the files), and in them only what got
          worse since then: a rule broken more often than before, or a file over 400 lines that got longer. A new file has to be clean,
          also one that was only moved or renamed. Without --diff everything counts
  --base  what --diff compares with, main if not given
Reads .kt and .java files in app/src/main and core/src/main. Ends with 1 if it finds any of these, else with 0:
  - a file over 400 lines
  - a line over 140 characters, unless it starts with // or *
  - !!
  - a catch block with nothing in it, or only a comment
  - Thread(, Thread {, thread( or thread { to start a thread by hand
  - Build.MODEL, MANUFACTURER, DEVICE or BRAND, except in the files named in PHONE_FILES
Comments and the words in strings are not code, but ${...} in a string is.
"""
import argparse
import collections
import os
import re
import subprocess
import sys

FOLDERS = ('app/src/main/', 'core/src/main/')
KINDS = ('.kt', '.java')
MOST_LINES = 400
MOST_CHARACTERS = 140
PHONE_FILES = ('QuirkRegistry.kt', 'DeviceReport.kt', 'PhotoSaver.kt', 'EditTimer.kt')

FORCED = re.compile(r'!!')
EMPTY_CATCH = re.compile(r'\bcatch\s*\([^)]*\)\s*\{\s*\}')
# Thread(, Thread {, thread( and thread {. After "): " a brace belongs to a function that returns a Thread
THREAD = re.compile(r'\bthread\s*[({]|\bThread\s*\(|(?<!\): )\bThread\s*\{')
PHONE = re.compile(r'\bBuild\s*\.\s*(MODEL|MANUFACTURER|DEVICE|BRAND)\b')

# what can end a stretch of code, of a comment, of a string and of a string over several lines
IN_CODE = re.compile(r"""//[^\n]*|/\*|\"""|"|'(?:\\.|[^'\\\n])+'|[{}]""")
IN_COMMENT = re.compile(r'/\*|\*/')
IN_STRING = re.compile(r'\\.|\$\{|"|\n')
IN_LONG_STRING = re.compile(r'\$\{|"{3,}')


def code_only(text):
    """The text with comments as spaces and the words of strings as underscores. Every line keeps its number."""
    out, at = [], 0
    # what we are inside of, innermost last: '{' for code, '/*', '"' or '"""'
    inside = ['{']
    ends = {'{': IN_CODE, '/*': IN_COMMENT, '"': IN_STRING, '"""': IN_LONG_STRING}

    def keep(part, as_what):
        out.append(part if as_what is None else re.sub(r'[^\n]', as_what, part))

    while at < len(text):
        now = inside[-1]
        hidden = {'{': None, '/*': ' '}.get(now, '_')
        m = ends[now].search(text, at)
        if not m:
            keep(text[at:], hidden)
            break
        keep(text[at:m.start()], hidden)
        found, at = m.group(), m.end()
        if found == '/*':
            inside.append('/*')
            keep(found, ' ')
        elif found == '*/' and now == '/*':
            inside.pop()
            keep(found, ' ')
        elif now == '{':
            if found.startswith('//'):
                keep(found, ' ')
            elif found.startswith("'"):
                keep(found, '_')
            else:
                keep(found, None)
                if found != '}':
                    inside.append(found)
                elif len(inside) > 1:
                    inside.pop()
        elif found == '${':
            inside.append('{')
            keep(found, None)
        elif found.startswith('\\'):
            keep(found, '_')
        else:
            # the end of a string. One line cannot hold an open one, so its end counts too
            inside.pop()
            keep(found, None)
    return ''.join(out)


def broken(path, text):
    """What is wrong in a file, in the order of its lines: pairs of a line number and what it is."""
    lines = text.removesuffix('\n').split('\n')
    found = []
    if len(lines) > MOST_LINES:
        found.append((len(lines), f'the file has {len(lines)} lines, at most {MOST_LINES}'))
    for n, line in enumerate(lines, 1):
        if len(line) > MOST_CHARACTERS and not line.lstrip().startswith(('//', '*')):
            found.append((n, f'{len(line)} characters, at most {MOST_CHARACTERS}'))
    code = code_only(text)

    def look(pattern, say):
        for m in pattern.finditer(code):
            found.append((code.count('\n', 0, m.start()) + 1, say(m)))
    look(FORCED, lambda m: '!! can crash the app')
    look(EMPTY_CATCH, lambda m: 'empty catch')
    look(THREAD, lambda m: 'a thread by hand')
    if os.path.basename(path) not in PHONE_FILES:
        look(PHONE, lambda m: f'Build.{m.group(1)} outside ' + ', '.join(PHONE_FILES))
    return sorted(found)


def worse(path, before, after):
    """What is wrong after a change that was not wrong before. A rule that is broken as often as before, or less, is let be."""
    old, new = broken(path, before), broken(path, after)
    old_lines, new_lines = before.split('\n'), after.split('\n')

    def rule(what):
        return re.sub(r'\d+', 'N', what)
    had, has = (collections.Counter(rule(what) for _, what in found) for found in (old, new))
    # the lines that were already wrong, so that the ones named are the likely new ones
    known = collections.Counter((rule(what), old_lines[n - 1].strip()) for n, what in old)
    out = []
    for n, what in new:
        kind, same = rule(what), (rule(what), new_lines[n - 1].strip())
        if kind.startswith('the file has'):
            # its line number is the length of the file
            if not had[kind] or n > next(m for m, w in old if rule(w) == kind):
                out.append((n, what))
        elif known[same]:
            known[same] -= 1
        elif has[kind] > had[kind]:
            out.append((n, what))
    return out


def git(*args):
    done = subprocess.run(['git', *args], capture_output=True, text=True)
    if done.returncode:
        sys.exit(f'git {" ".join(args)}: {done.stderr.strip()}')
    return done.stdout


def all_files():
    return [os.path.join(where, f).replace(os.sep, '/') for top in FOLDERS for where, _, files in os.walk(top.rstrip('/')) for f in files]


def changed_files(start):
    """What was added or changed since a commit: a path, and whether it was there then."""
    # a moved file counts as added, so it cannot carry new findings in unseen
    listed = git('diff', '--name-status', '--no-renames', '-z', '--diff-filter=AM', start, 'HEAD').split('\0')[:-1]
    return {path: letter == 'M' for letter, path in zip(listed[::2], listed[1::2])}


def main():
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument('--diff', action='store_true', help='only files that this branch added or changed')
    ask.add_argument('--base', default='main', help='what --diff compares with (main)')
    want = ask.parse_args()
    os.chdir(git('rev-parse', '--show-toplevel').strip())
    start = git('merge-base', want.base, 'HEAD').strip() if want.diff else None
    listed = changed_files(start) if want.diff else dict.fromkeys(all_files(), False)
    # a file that is deleted but not committed yet has nothing to read
    files = sorted(p for p in listed if p.startswith(FOLDERS) and p.endswith(KINDS) and os.path.isfile(p))
    count = 0
    for path in files:
        with open(path, encoding='utf-8') as f:
            text = f.read()
        for line, what in worse(path, git('show', f'{start}:{path}'), text) if listed[path] else broken(path, text):
            print(f'{path}:{line}: {what}')
            count += 1
    print(f'{count} found in {len(files)} files')
    return 1 if count else 0


if __name__ == '__main__':
    sys.exit(main())
