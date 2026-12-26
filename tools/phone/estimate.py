#!/usr/bin/env python3
"""Estimates what the phone's graphics chip could save, without the phone.

The processor's side is measured: step times from the phone's own notes, shared out by the ARM instructions each part needs
(counted in an emulator, see tools/arm). The graphics chip's side comes from Arm's Mali Offline Compiler, which knows how many
cycles a shader takes on this very chip. It does not know about waiting for memory, about other apps or about heat, so the
result is a range and never replaces a try on the phone.

Usage: tools/phone/estimate.py path/to/malioc      Needs ANDROID_HOME with an NDK, for glslc.
malioc is part of Arm Performance Studio, free from developer.arm.com, and is not kept here because of its licence.
"""
import glob, json, os, subprocess, sys, tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
KNOWN = """#version 450
layout(local_size_x = 16) in;
layout(binding = 0) buffer B { float a[]; };
void main() { float x = a[gl_GlobalInvocationID.x], y = x + .5; for (int i = 0; i < 64; i++) x = x * y + y; a[gl_GlobalInvocationID.x] = x; }
"""


def cycles(malioc, core, source):
    """Shader core cycles per pixel, for the pipeline that takes longest."""
    glslc = sorted(glob.glob(os.environ["ANDROID_HOME"] + "/ndk/*/shader-tools/*/glslc"))[-1]
    with tempfile.TemporaryDirectory() as work:
        out = work + "/shader.comp.spv"
        subprocess.run([glslc, "-O", "--target-env=vulkan1.1", "-fshader-stage=compute", source, "-o", out], check=True)
        text = subprocess.run([malioc, "--vulkan", "--core", core, "--spirv", "--format", "json", out], check=True, capture_output=True, text=True).stdout
    path = json.loads(text)["shaders"][0]["variants"][0]["performance"]["longest_path_cycles"]["cycle_count"]
    if any(c is None for c in path):
        raise SystemExit(f"{source}: the tool cannot tell how long its loops run")
    return max(path)


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    malioc, phone = sys.argv[1], json.load(open(HERE + "/phone.json"))
    gpu = phone["gpu"]
    with tempfile.NamedTemporaryFile("w", suffix=".comp") as f:
        f.write(KNOWN)
        f.flush()
        known = cycles(malioc, gpu["name"], f.name)
    if not 1.9 < known < 2.2:
        raise SystemExit(f"64 multiply-adds should take 2 cycles, not {known}: this version of the tool counts differently")

    work = phone["develop_instructions"]
    best = copy = 0
    print(f"{'step':34}{'cycles':>8}{gpu['name'] + ' at best':>20}" + "".join(f"{'processor, ' + k:>26}" for k in phone["photo_ms"]))
    for name, step in phone["steps"].items():
        c = cycles(malioc, gpu["name"], f"{HERE}/{name}")
        n = phone["pixels"] / step["every"]
        ms = n * c / (gpu["cores"] * gpu["ghz"] * 1e6)
        best += ms
        copy += n * step["bytes"] / (phone["memory_gb_per_s"] / 2 * 1e6)  # half of what the memory can do on paper
        print(f"{step['what']:34}{c:8.1f}{ms:17.0f} ms" + "".join(f"{t['develop'] * work[name] / work['all']:23.0f} ms" for t in phone["photo_ms"].values()))

    print("\nBoth at once: the graphics chip takes the denoisers while the processor does the rest of developing")
    moved = sum(work[name] for name in phone["steps"]) / work["all"]
    for mode, t in phone["photo_ms"].items():
        total, rest = sum(t.values()), t["develop"] * (1 - moved)
        # at best nothing waits. At worst the chip reaches a third of its speed and the two take turns
        fast, slow = max(rest, best) + copy, rest + 3 * best + 2 * copy
        print(f"  {mode}: photo {total} ms, of it develop {t['develop']} ms -> develop {fast:.0f} to {slow:.0f} ms, whole photo {(fast - t['develop']) / total * 100:+.0f} to {(slow - t['develop']) / total * 100:+.0f} %")


main()
