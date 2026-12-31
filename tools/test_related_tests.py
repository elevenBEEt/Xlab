#!/usr/bin/env python3
"""Run with: python3 tools/test_related_tests.py"""
import os
import subprocess
import tempfile
import unittest

import related_tests as r

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
CLASSES = r.test_classes(ROOT)


def pick(*paths, letter='M'):
    return r.choose([(letter, p) for p in paths], CLASSES)


class RelatedTests(unittest.TestCase):
    def full(self, *paths, letter='M'):
        core, app, why = pick(*paths, letter=letter)
        self.assertIsNone(core, paths)
        self.assertEqual(r.ALL, r.tasks(core, app))
        return why

    def test_every_test_class_has_a_place(self):
        self.assertGreater(len(CLASSES['core']) + len(CLASSES['app']), 70)
        self.assertEqual([], r.homeless(CLASSES))
        self.assertEqual(['new.OddTest', 'OddTest'], r.homeless({'core': ['new.OddTest'], 'app': ['OddTest']}))

    def test_every_name_in_a_row_is_a_test(self):
        for name, (_, core, app) in r.ROWS.items():
            for part, patterns in (('core', core), ('app', app)):
                for p in patterns:
                    self.assertTrue(any(r.fits(c, [p]) for c in CLASSES[part]), f'{name}: {p}')

    def test_every_file_named_is_there(self):
        for p in [p for files, _, _ in r.ROWS.values() for p in files] + r.SHARED:
            self.assertTrue(os.path.exists(os.path.join(ROOT, p.split('*')[0])), p)

    def test_a_panel_runs_little_and_the_editor_more(self):
        core, app, _ = pick(r.APP + 'ui/edit/Crop.kt')
        self.assertEqual((set(), {'CropToolTest', 'LayoutTest', 'EditPageTest', 'ScreensTest', 'SmallMistakesTest'}), (core, app))
        core, app, _ = pick(r.APP + 'ui/edit/EditPage.kt', r.APP + 'ui/edit/Crop.kt')
        self.assertEqual(set(), core)
        self.assertIn('*ToolTest', app)
        core, app, _ = pick(r.CORE + 'edit/Masks.kt')
        run = r.tasks(core, app)
        self.assertIn('com.xlab.core.edit.*', run)
        self.assertIn('com.xlab.camera.*ToolTest', run)
        # the other half still has to compile
        self.assertIn(':core:compileTestKotlin', r.tasks(set(), {'CueTest'}))
        self.assertIn(':app:compileDebugUnitTestKotlin', r.tasks({'save.*'}, set()))

    def test_drawing_the_edited_photo_is_more_than_saving(self):
        app = pick(r.APP + 'save/Redo.kt')[1]
        self.assertTrue({'HandsOnTest', '*ToolTest', 'LibraryTest', 'StoresTest'} <= app)
        self.assertNotIn('HandsOnTest', pick(r.APP + 'save/Foreign.kt')[1])

    def test_core_knows_nothing_of_the_app(self):
        with open(os.path.join(ROOT, 'core/build.gradle.kts'), encoding='utf-8') as f:
            self.assertNotIn('project(', f.read())
        for files, core, _ in r.ROWS.values():
            if all(p.startswith(r.APP) for p in files):
                self.assertEqual([], core, files)

    def test_what_is_not_sure_runs_everything(self):
        for p in ('core/src/main/cpp/detail.h', r.CORE + 'NativeImage.kt', r.CORE + 'settings/Settings.kt', r.CORE + 'raw/Raw.kt', r.CORE + 'edit/PhotoEdit.kt',
                  r.CORE + 'job/ProcessingQueue.kt', r.CORE + 'new/Thing.kt', r.APP + 'App.kt', r.APP + 'save/PhotoSaver.kt', r.APP + 'render/LookPreview.kt',
                  'app/src/main/AndroidManifest.xml', 'app/src/main/res/values/x.xml', 'gradle/libs.versions.toml', 'app/build.gradle.kts', 'tools/sign.sh',
                  r.APP_TESTS + 'EditorOnScreen.kt', r.APP_TESTS + 'OpenTool.kt', r.CORE_TESTS + 'night/Scenes.kt', 'app/src/test/resources/sample.jpg'):
            self.full(p)
            # also beside something small
            self.full('README.md', r.APP + 'ui/edit/Crop.kt', p)

    def test_moving_files_or_many_rows_runs_everything(self):
        for letter in ('D', 'R090'):
            self.full(r.APP + 'ui/edit/Crop.kt', letter=letter)
        three = [r.CORE + 'look/Look.kt', r.CORE + 'camera/Aim.kt', r.APP + 'save/Redo.kt']
        self.assertIsNotNone(pick(*three)[0])
        self.assertIn('4 rows', self.full(*three, r.APP + 'ui/Cue.kt')[0])

    def test_text_runs_nothing_and_a_test_runs_itself(self):
        core, app, why = pick('README.md', 'docs/images/screens.png', 'CLAUDE.md')
        self.assertEqual([], r.tasks(core, app))
        self.assertEqual(3, len(why))
        self.assertEqual(({'edit.MasksTest'}, {'CueTest'}), pick(r.CORE_TESTS + 'edit/MasksTest.kt', r.APP_TESTS + 'CueTest.kt')[:2])
        self.assertEqual({'NativeTest'}, pick(r.CORE_TESTS + 'NativeTest.kt')[0])

    def test_git_tells_what_changed(self):
        before = os.getcwd()
        with tempfile.TemporaryDirectory() as d:
            os.chdir(d)
            try:
                def git(*a):
                    subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false', *a], check=True, capture_output=True)

                def write(name, text):
                    with open(name, 'w') as f:
                        f.write(text)
                git('init', '-b', 'main')
                for n in ('kept', 'gone', 'moved', 'uncommitted'):
                    write(n, f'{n}\n' * 20)
                git('add', '.')
                git('commit', '-m', 'one')
                git('checkout', '-b', 'work')
                write('kept', 'other')
                git('rm', 'gone')
                git('mv', 'moved', 'new name')
                git('add', '.')
                git('commit', '-m', 'two')
                write('uncommitted', 'other')
                write('not added', 'x')
                self.assertEqual({('M', 'kept'), ('D', 'gone'), ('R100', 'moved'), ('R100', 'new name'), ('M', 'uncommitted'), ('A', 'not added')}, set(r.changed('main')))
            finally:
                os.chdir(before)


if __name__ == '__main__':
    unittest.main()
