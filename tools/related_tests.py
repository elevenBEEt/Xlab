#!/usr/bin/env python3
"""Runs the tests that belong to what was changed, or all of them where that is not sure.

Usage: tools/related_tests.py [--show] [--full] [--base origin/main]
  --show  only says what would run, and why
  --full  everything: all tests, lint and the release build
Compares with where the branch left the base, and counts what is not committed yet.
A test class that is in no row below ends it with an error: give it its place first.
"""
import argparse
import fnmatch
import os
import re
import subprocess
import sys

CORE = 'core/src/main/kotlin/com/xlab/core/'
APP = 'app/src/main/java/com/xlab/camera/'
CORE_TESTS = 'core/src/test/kotlin/com/xlab/core/'
APP_TESTS = 'app/src/test/java/com/xlab/camera/'
ALL = ['test', 'lint', ':app:assembleRelease']
GRADLE = ['./gradlew', '--offline', '--parallel', '--continue']

# what is changed: (files, tests in core, tests in app). The first row that fits counts.
# core knows nothing of the app, so what changes only in the app needs no tests of core
EDITOR = ['EditPageTest', 'EditTimerTest', 'ZoomOutTest', 'PhotoRoomTest', '*ToolTest', '*ToolsTest', 'LayoutTest', 'ScreensTest', 'SmallMistakesTest', 'LibraryTest']
PANEL = ['LayoutTest', 'EditPageTest', 'ScreensTest', 'SmallMistakesTest']
CAMERA = ['HandsOnTest', 'LaunchTest', 'ShutterLookTest', 'SpotFocusTest', 'TapFocusTest', 'FarWhenSharperTest', 'PhoneStateTest', 'SteadinessTest',
          'RawPaceTest', 'LightTest', 'CueTest', 'TestingOverlayTest', 'StoresTest', 'TeardownTest', 'CameraDeviceCatalogTest', 'SilentCameraTest', 'CameraStreamsTest']
SAVING = ['LibraryTest', 'EditPageTest', 'StoresTest', 'ScreensTest', 'PresetToolTest']
ROWS = {
    'the crop panel': ([APP + 'ui/edit/Crop.kt'], [], ['CropToolTest'] + PANEL),
    'the mask panel': ([APP + 'ui/edit/Masking.kt'], [], ['MaskToolTest'] + PANEL),
    'the presets panel': ([APP + 'ui/edit/Presets.kt'], [], ['PresetToolTest'] + PANEL),
    'a color panel': ([APP + 'ui/edit/%s.kt' % f for f in ('Curve', 'Grading', 'Mixer')], [], ['ColorToolsTest'] + PANEL),
    'the editor on the screen': ([APP + 'ui/edit/*'], [], EDITOR),
    'the editor': ([CORE + 'edit/*'], ['edit.*', 'render.*', 'look.*', 'NativeTest', 'NativePairsTest'], EDITOR + ['HandsOnTest', 'StoresTest', 'LookSampleTest']),
    'how a photo is drawn': ([CORE + 'render/*'], ['edit.*', 'render.*', 'look.*', 'raw.DevelopTest', 'camera.PhotoPathTest', 'NativeTest', 'NativePairsTest'],
                             EDITOR + ['HandsOnTest', 'StoresTest', 'LookSampleTest']),
    'films': ([CORE + 'look/*', 'app/src/main/assets/looks/*'], ['look.*', 'edit.*', 'render.*', 'settings.*', 'save.*', 'raw.DevelopTest', 'NativeTest'],
              EDITOR + ['HandsOnTest', 'StoresTest', 'LookSampleTest', 'ShutterLookTest']),
    'developing': ([CORE + 'raw/*'], ['raw.*', 'night.*', 'camera.FarFocusTest', 'NativeTest', 'NativePairsTest'],
                   ['LightTest', 'NightLampPathTest', 'RawPaceTest', 'SteadinessTest', 'StoresTest', 'TestingOverlayTest']),
    'night and merging': ([CORE + 'night/*'], ['night.*', 'raw.*', 'camera.*', 'face.*', 'NativeTest', 'NativePairsTest'], ['NightLampPathTest'] + CAMERA),
    'faces': ([CORE + 'face/*'], ['camera.*', 'face.*', 'night.*', 'raw.*', 'NativeTest'], ['ScreensTest'] + CAMERA),
    'the camera': ([APP + 'camera/*'], [], ['ScreensTest', 'NightLampPathTest'] + CAMERA),
    'camera rules': ([CORE + 'camera/*'], ['camera.*', 'face.*', 'night.*', 'raw.*'], ['ScreensTest', 'NightLampPathTest'] + CAMERA),
    # it draws the photo that is shown and saved
    'the edited photo': ([APP + 'save/Redo.kt'], [], EDITOR + ['HandsOnTest', 'StoresTest']),
    'saving': ([APP + 'save/*'], [], SAVING),
    'names of photos': ([CORE + 'save/*'], ['save.*', 'edit.*'], SAVING),
    'the screens': ([APP + 'ui/*'], [], ['ScreensTest', 'LaunchTest', 'HandsOnTest', 'LayoutTest', 'CueTest', 'LookSampleTest', 'ShutterLookTest', 'TestingOverlayTest', 'EditPageTest']),
}

# many parts rest on these, or what they write into files has to be read again later
SHARED = [CORE + '*.kt', CORE + 'settings/*', CORE + 'raw/Raw.kt', CORE + 'edit/PhotoEdit.kt', APP + 'save/PhotoSaver.kt']
# nothing in the app comes from these
TEXT = ['*.md', 'docs/*', '.gitignore', 'tools/related_tests.py', 'tools/test_related_tests.py']
# what these test always needs all tests
ONLY_FULL = ['job.*', 'diag.*', 'settings.*']


def fits(name, patterns):
    return any(fnmatch.fnmatchcase(name, p) for p in patterns)


def folder_fits(path, patterns):
    """As fits, but a star in a pattern for Kotlin files stays in its folder."""
    return any(fnmatch.fnmatchcase(path, p) and (p.startswith(('app/src/main/assets', 'docs', '*')) or path.count('/') == p.count('/')) for p in patterns)


def test_classes(root='.'):
    """Test classes as the rows call them: with their folder in core, only the name in app."""
    found = {'core': [], 'app': []}
    for part, top in (('core', CORE_TESTS), ('app', APP_TESTS)):
        for where, _, files in os.walk(os.path.join(root, top)):
            for f in files:
                with open(os.path.join(where, f), encoding='utf-8') as text:
                    tests = '@Test' in text.read()
                if tests and f.endswith('.kt') and f != 'EditorOnScreen.kt':
                    inside = os.path.relpath(where, os.path.join(root, top)).replace(os.sep, '.')
                    found[part].append(f[:-3] if inside == '.' else inside + '.' + f[:-3])
    return found


def homeless(classes):
    core = [p for _, c, _ in ROWS.values() for p in c] + ONLY_FULL
    app = [p for _, _, a in ROWS.values() for p in a]
    return [c for c in classes['core'] if not fits(c, core)] + [c for c in classes['app'] if not fits(c, app)]


def choose(changes, classes):
    """What to run for changes, pairs of a git letter and a path: (core tests, app tests, reasons), or None for the tests if it is all."""
    core, app, rows, why, full = set(), set(), set(), [], []
    for letter, path in changes:
        own = next(((part, path[len(top):-3].replace('/', '.')) for part, top in (('core', CORE_TESTS), ('app', APP_TESTS)) if path.startswith(top)), None)
        if folder_fits(path, TEXT):
            why.append(f'{path}: only text, no tests')
        elif letter[0] in 'DR':
            full.append(f'{path}: moved or removed')
        elif own and own[1] in classes[own[0]]:
            (core if own[0] == 'core' else app).add(own[1])
            why.append(f'{path}: runs itself')
        elif own:
            full.append(f'{path}: other tests rest on it')
        elif folder_fits(path, SHARED):
            full.append(f'{path}: many parts rest on it')
        else:
            row = next((n for n, (files, _, _) in ROWS.items() if folder_fits(path, files)), None)
            if row is None:
                full.append(f'{path}: in no row')
            else:
                rows.add(row)
                core.update(ROWS[row][1])
                app.update(ROWS[row][2])
                why.append(f'{path}: {row}')
    if len(rows) > 3:
        full.append(f'{len(rows)} rows at once: ' + ', '.join(sorted(rows)))
    return (None, None, full) if full else (core, app, why)


def tasks(core, app):
    if core is None:
        return ALL
    if not core and not app:
        return []
    out = [':core:test'] + [x for c in sorted(core) for x in ('--tests', 'com.xlab.core.' + c)] if core else [':core:compileTestKotlin']
    out += [':app:testDebugUnitTest'] + [x for a in sorted(app) for x in ('--tests', 'com.xlab.camera.' + a)] if app else [':app:compileDebugUnitTestKotlin']
    return out


def git(*args):
    return subprocess.run(['git', *args], check=True, capture_output=True, text=True).stdout


def changed(base):
    start = git('merge-base', base, 'HEAD').strip()
    listed = git('diff', '--name-status', '-z', '-M', start).split('\0')[:-1]
    out = []
    while listed:
        letter = listed.pop(0)
        out.append((letter, listed.pop(0)))
        # a moved file has a second name
        if letter[0] in 'RC':
            out.append((letter, listed.pop(0)))
    return out + [('A', p) for p in git('ls-files', '--others', '--exclude-standard', '-z').split('\0') if p]


def main():
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument('--show', action='store_true')
    ask.add_argument('--full', action='store_true')
    ask.add_argument('--base', default='origin/main')
    want = ask.parse_args()
    os.chdir(git('rev-parse', '--show-toplevel').strip())
    classes = test_classes()
    lost = homeless(classes)
    if lost:
        sys.exit('In no row of tools/related_tests.py: ' + ', '.join(lost))
    core, app, why = (None, None, ['asked for']) if want.full else choose(changed(want.base), classes)
    print('FULL' if core is None else 'RELATED' if core or app else 'NO TESTS')
    for line in why:
        print('  ' + line)
    run = tasks(core, app)
    if not run:
        return 0
    print(' '.join(GRADLE + run), flush=True)
    return 0 if want.show else subprocess.run(GRADLE + run).returncode


if __name__ == '__main__':
    sys.exit(main())
