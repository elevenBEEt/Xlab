#!/usr/bin/env python3
"""Run with: python3 tools/test_guardrails.py

Plants a file with one mistake of each kind in core and checks that Gradle names every one of them. Takes the file away again.
"""
import os
import subprocess
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PLANTED = os.path.join(ROOT, 'core/src/main/kotlin/com/xlab/core/Planted.kt')

CODE = '''package com.xlab.core

import kotlin.math.PI

fun tooLong(a: Int): Int {
%s
    return a
}

fun tooComplex(a: Int): Int {
%s
    return a
}

fun tooDeep(a: Int) {
    if (a > 0) { if (a > 1) { if (a > 2) { if (a > 0) { if (a > 1) println(a) } } } }
}

fun swallows() {
    try { println() } catch (ignored: Exception) { }
}

fun magic(a: Int) = a * 7919
''' % ('\n'.join('    println(a)' for _ in range(61)), '\n'.join('    if (a > 2) println(a)' for _ in range(16)))

NAMED = ['LongMethod', 'CyclomaticComplexMethod', 'NestedBlockDepth', 'EmptyCatchBlock', 'MagicNumber', 'standard:no-unused-imports']


def gradle(*args):
    run = subprocess.run(['./gradlew', '--offline', '--continue', *args], cwd=ROOT, capture_output=True, text=True)
    return run.returncode, run.stdout + run.stderr


class Guardrails(unittest.TestCase):
    def test_new_mistakes_are_named(self):
        self.assertFalse(os.path.exists(PLANTED), 'left over from before, look at it and delete it')
        try:
            with open(PLANTED, 'w', encoding='utf-8') as f:
                f.write(CODE)
            code, said = gradle(':detekt', ':ktlint')
        finally:
            os.remove(PLANTED)
        about = [line for line in said.splitlines() if 'Planted.kt' in line]
        for rule in NAMED:
            with self.subTest(rule):
                self.assertTrue(any(rule in line for line in about), said[-3000:])
        self.assertNotEqual(0, code)

    def test_the_code_as_it_is_passes(self):
        code, said = gradle(':detekt', ':ktlint')
        self.assertEqual(0, code, said[-3000:])

    def test_the_full_check_runs_them(self):
        code, said = gradle('lint', '--dry-run')
        self.assertEqual(0, code, said[-3000:])
        for task in (':detekt', ':ktlint', ':checkRules'):
            with self.subTest(task):
                self.assertIn(task + ' SKIPPED', said)


if __name__ == '__main__':
    unittest.main()
