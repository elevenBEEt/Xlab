#!/usr/bin/env python3
"""Run with: python3 tools/test_check_rules.py"""
import os
import subprocess
import sys
import tempfile
import unittest

import check_rules as c

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'check_rules.py')
APP = 'app/src/main/java/com/xlab/camera/'
CORE = 'core/src/main/kotlin/com/xlab/core/'


def lines_found(text, path=APP + 'Some.kt'):
    return [line for line, _ in c.broken(path, text)]


class Rules(unittest.TestCase):
    def clean(self, text, path=APP + 'Some.kt'):
        self.assertEqual([], c.broken(path, text), text)

    def finds(self, word, line, text, path=APP + 'Some.kt'):
        found = c.broken(path, text)
        self.assertEqual([line], [n for n, _ in found], text)
        self.assertIn(word, found[0][1])

    def test_a_file_has_at_most_400_lines(self):
        self.clean('val a = 1\n' * 400)
        self.clean('val a = 1\n' * 399 + 'val a = 1')
        self.finds('401 lines', 401, 'val a = 1\n' * 401)
        self.finds('401 lines', 401, 'val a = 1\n' * 400 + 'val a = 1')

    def test_a_line_has_at_most_140_characters(self):
        self.clean('x' * 140 + '\n')
        self.finds('141 characters', 2, 'val a = 1\n' + 'x' * 141 + '\n')
        # characters, not bytes
        self.clean('é' * 140)

    def test_long_comment_lines_are_fine_but_not_code_with_a_comment_behind(self):
        self.clean('    // ' + 'x' * 200)
        self.clean('/**\n     * ' + 'x' * 200 + '\n */')
        self.finds('characters', 1, 'val a = 1 // ' + 'x' * 200)

    def test_not_null_by_force(self):
        self.finds('!!', 2, 'val a = b\nval c = a!!.size')
        self.finds('!!', 1, 'val a = "size ${b!!.size}"')
        self.finds('!!', 1, 'val a = """size ${b!!.size}"""')
        self.clean('if (!a && b != c) d()')
        self.assertEqual([1, 1], lines_found('f(a!!, b!!)'))

    def test_empty_catch(self):
        self.finds('catch', 1, 'try { a() } catch (e: Exception) {}')
        self.finds('catch', 2, 'try { a()\n} catch (_: IOException) {\n\n}')
        # words do not handle it
        self.finds('catch', 1, 'try { a() } catch (e: Exception) { /* never mind */ }')
        self.finds('catch', 1, 'try { a() } catch (e: Exception) {\n    // never mind\n}')
        self.clean('try { a() } catch (e: Exception) { log(e) }')
        self.clean('val a = try { b() } catch (e: Exception) { "" }')
        self.clean('val a = try { b() } catch (e: Exception) { null }')

    def test_raw_threads(self):
        self.finds('thread', 1, 'Thread(work, "name").start()')
        self.finds('thread', 1, 'java.lang.Thread(work).start()')
        self.clean('HandlerThread("camera").start()')
        self.clean('Executors.newSingleThreadExecutor()')
        self.clean('Thread.sleep(5)')

    def test_every_way_to_start_a_thread(self):
        for text in ('Thread(work).start()', 'Thread { work() }.start()', 'thread(name = "x") { work() }', 'thread { work() }',
                     'val t = thread(start = false) {}', 'class A : Thread() {}', 'kotlin.concurrent.thread {}',
                     'val t = held ?: Thread { work() }', 'class A : Thread {'):
            with self.subTest(text):
                self.finds('thread', 1, text)
        self.clean('myThread(x); myThread { }; HandlerThread { }; newSingleThread(x)')
        self.clean('val thread = worker; thread.join(); threads(2); if (a == thread) {}')
        self.clean('// thread { }\nval a = "Thread { } thread()"')
        # a type before the body of a function is no start
        self.clean('fun worker(): Thread {\n    return held\n}')

    def test_phone_names_only_where_they_belong(self):
        for name in ('MODEL', 'MANUFACTURER', 'DEVICE', 'BRAND'):
            self.finds('Build.' + name, 1, f'val a = Build.{name}')
            self.finds('Build.' + name, 1, f'val a = "${{Build.{name}}}"')
            for file in ('QuirkRegistry', 'DeviceReport', 'PhotoSaver', 'EditTimer'):
                self.clean(f'val a = Build.{name}', APP + f'new/{file}.kt')
        self.finds('Build.MODEL', 1, 'val a = Build.MODEL', APP + 'NotPhotoSaver.kt')
        self.clean('val a = Build.VERSION.SDK_INT')
        # only this rule is lifted there
        self.finds('!!', 1, 'val a = b!!', APP + 'QuirkRegistry.kt')

    def test_comments_and_words_are_not_code(self):
        bad = 'a!! Thread(x) Build.MODEL catch (e: E) {}'
        self.clean(f'// {bad}\n/* {bad}\n /* {bad} */ {bad} */\nval a = "{bad}"\nval b = """{bad}\n " {bad}"""')
        # and what follows them is code again
        for before in ('/* a /* b */ c */', '"//"', '"\\""', '""', '"""a"b""""', "'\"'", "'\\''", '"${f("}")}"', '"${ if (a) { "{" } else "" }"', '"http://x"'):
            self.finds('!!', 1, before + ' + a!!')

    def test_line_numbers_stay_right_after_comments_and_long_strings(self):
        self.finds('!!', 6, '/* a\n b */\nval a = """\n c\n"""\nb!!')


class OnDisk(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = folder.name
        self.git('init', '-b', 'main')

    def git(self, *args):
        subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false', *args], cwd=self.root, check=True, capture_output=True)

    def write(self, path, text):
        full = os.path.join(self.root, path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, 'w', encoding='utf-8') as f:
            f.write(text)

    def commit(self):
        self.git('add', '-A')
        self.git('commit', '--allow-empty', '-m', 'x')

    def run_it(self, *args, where='.'):
        done = subprocess.run([sys.executable, SCRIPT, *args], cwd=os.path.join(self.root, where), capture_output=True, text=True)
        self.assertNotIn('Traceback', done.stderr)
        return done.returncode, done.stdout + done.stderr

    def test_looks_at_kotlin_and_java_of_both_parts_only(self):
        self.write(APP + 'Good.kt', 'val a = 1\n')
        for path in ('app/src/test/java/A.kt', 'core/src/test/kotlin/B.kt', 'tools/C.kt', APP + 'notes.txt', 'core/src/main/cpp/d.h'):
            self.write(path, 'a!!\n')
        self.assertEqual(0, self.run_it()[0])
        self.write(APP + 'Bad.kt', 'a!!\n')
        self.write(CORE + 'raw/Bad.java', 'x();\nnew Thread(y).start();\n')
        code, said = self.run_it()
        self.assertEqual(1, code)
        self.assertIn(APP + 'Bad.kt:1: ', said)
        self.assertIn(CORE + 'raw/Bad.java:2: ', said)
        self.assertNotIn('Good.kt', said)
        # also from a folder inside
        self.assertEqual((code, said), self.run_it(where='tools'))

    def test_diff_looks_only_at_what_the_branch_added_or_changed(self):
        self.write(APP + 'Old.kt', 'a!!\n')
        self.write(APP + 'Changed.kt', 'val a = 1\n')
        self.write(APP + 'Gone.kt', 'b!!\n')
        self.commit()
        self.git('checkout', '-b', 'work')
        self.assertEqual(0, self.run_it('--diff')[0])
        os.remove(os.path.join(self.root, APP + 'Gone.kt'))
        self.write('app/src/test/java/A.kt', 'a!!\n')
        self.commit()
        self.assertEqual(0, self.run_it('--diff')[0])
        self.write(APP + 'Changed.kt', 'a!!\n')
        self.write(CORE + 'Néw.kt', 'a!!\n')
        self.commit()
        code, said = self.run_it('--diff')
        self.assertEqual(1, code)
        self.assertIn('Changed.kt:1: ', said)
        self.assertIn('Néw.kt:1: ', said)
        self.assertNotIn('Old.kt', said)

    def test_diff_leaves_out_what_main_got_meanwhile(self):
        self.write(APP + 'Theirs.kt', 'a!!\n')
        self.commit()
        self.git('checkout', '-b', 'work')
        self.git('checkout', 'main')
        # mended there, and still the old one here
        self.write(APP + 'Theirs.kt', 'a\n')
        self.commit()
        self.git('checkout', 'work')
        self.write(APP + 'Mine.kt', 'val a = 1\n')
        self.commit()
        self.assertEqual(0, self.run_it('--diff')[0])

    def test_diff_with_another_base_and_with_none(self):
        self.write(APP + 'Bad.kt', 'a!!\n')
        self.commit()
        self.git('branch', '-m', 'trunk')
        self.assertEqual(0, self.run_it('--diff', '--base', 'trunk')[0])
        # not being able to look is no pass
        code, said = self.run_it('--diff')
        self.assertEqual(1, code)
        self.assertIn('main', said)

    def ratchet(self, before, after, path=APP + 'Some.kt'):
        """The exit code and words of --diff for a branch that turns one text of a file into another."""
        self.write(path, before)
        self.commit()
        self.git('checkout', '-q', '-B', 'work')
        self.write(path, after)
        self.commit()
        done = self.run_it('--diff')
        self.git('checkout', '-q', 'main')
        return done

    def passes(self, before, after):
        code, said = self.ratchet(before, after)
        self.assertEqual(0, code, said)

    def fails(self, word, before, after):
        code, said = self.ratchet(before, after)
        self.assertEqual(1, code, said)
        self.assertIn(word, said)

    def test_old_findings_do_not_stop_a_change(self):
        old = 'a!!\nThread(x)\n' + 'x' * 141 + '\ncatch (e: E) {}\nBuild.MODEL\n'
        self.passes(old, old + 'val b = 1\n')
        # also when they move down, or their lines are changed and stay as bad as before
        self.passes(old, 'val b = 1\n' + old.replace('x' * 141, 'y' * 150).replace('a!!', 'b!!'))

    def test_one_more_of_any_kind_stops_it(self):
        for n, (word, bad) in enumerate((('!!', 'a!!'), ('thread', 'Thread(x)'), ('characters', 'x' * 141),
                                         ('catch', 'catch (e: E) {}'), ('Build.MODEL', 'Build.MODEL'))):
            with self.subTest(word):
                path = APP + f'F{n}.kt'
                code, said = self.ratchet(bad + '\n', bad + '\n' + bad + '\n', path)
                self.assertEqual(1, code, said)
                self.assertIn(path + ':2: ', said)
                self.assertIn(word, said)
                # the one that was there is not named
                self.assertNotIn(path + ':1: ', said)

    def test_the_line_that_is_named_is_the_new_one_also_when_the_old_moved_in(self):
        code, said = self.ratchet('a!!\n', 'if (b) {\n    a!!\n}\nc!!\n')
        self.assertEqual(1, code, said)
        self.assertIn(':4: ', said)
        self.assertNotIn(':2: ', said)

    def test_fewer_of_one_kind_does_not_pay_for_another(self):
        self.fails('thread', 'a!!\nb!!\n', 'Thread(x)\n')
        self.fails('Build.BRAND', 'Build.MODEL\n', 'Build.BRAND\n')

    def test_a_long_file_may_not_get_longer(self):
        line = 'val a = 1\n'
        self.passes(line * 450, 'val b = 2\n' + line * 449)
        self.passes(line * 451, line * 420)
        self.fails('451 lines', line * 450, line * 451)
        self.fails('401 lines', line * 400, line * 401)
        self.passes(line * 300, line * 400)

    def test_what_was_mended_is_not_allowed_back(self):
        # the base is where the branch left it, not what the branch held in between
        self.write(APP + 'Some.kt', 'val a = 1\n')
        self.commit()
        self.git('checkout', '-q', '-b', 'work')
        self.write(APP + 'Some.kt', 'a!!\n')
        self.commit()
        self.write(APP + 'Some.kt', 'a!!\nval b = 1\n')
        self.commit()
        self.assertEqual(1, self.run_it('--diff')[0])

    def test_compares_with_where_the_branch_left_not_with_main_now(self):
        self.write(APP + 'Some.kt', 'val a = 1\n')
        self.commit()
        self.git('checkout', '-q', '-b', 'work')
        self.write(APP + 'Some.kt', 'a!!\n')
        self.commit()
        self.git('checkout', '-q', 'main')
        self.write(APP + 'Some.kt', 'z!!\n')
        self.commit()
        self.git('checkout', '-q', 'work')
        self.assertEqual(1, self.run_it('--diff')[0])

    def test_a_new_file_has_to_be_clean_also_when_it_was_moved(self):
        self.write(APP + 'Old.kt', 'a!!\n' + 'val a = 1\n' * 20)
        self.commit()
        self.git('checkout', '-q', '-b', 'work')
        self.git('mv', APP + 'Old.kt', APP + 'Moved.kt')
        self.commit()
        code, said = self.run_it('--diff')
        self.assertEqual(1, code, said)
        self.assertIn('Moved.kt:1: ', said)

    def test_the_full_run_forgives_nothing(self):
        self.passes('a!!\n', 'a!!\nval b = 1\n')
        self.assertEqual(1, self.run_it()[0])

    def test_help(self):
        code, said = self.run_it('--help')
        self.assertEqual(0, code)
        self.assertIn('--diff', said)
        self.assertIn('400 lines', said)


if __name__ == '__main__':
    unittest.main()
