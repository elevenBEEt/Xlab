"""Puts four test pictures side by side for the README. First: ./gradlew :app:testDebugUnitTest --tests '*picturesForTheReadme'"""
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
WIDE, GAP, EDGE, ROUND = 430, 36, 6, 42

screens = [Image.open(ROOT / f"app/build/screens/readme-{name}.png").convert("RGB") for name in ("camera", "edit", "photos", "settings")]
high = WIDE * screens[0].height // screens[0].width
out = Image.new("RGBA", (4 * (WIDE + 2 * EDGE) + 3 * GAP, high + 2 * EDGE), (0, 0, 0, 0))
for i, screen in enumerate(screens):
    phone = Image.new("RGB", (WIDE + 2 * EDGE, high + 2 * EDGE), (60, 60, 64))
    inside = Image.new("L", (WIDE * 4, high * 4))
    ImageDraw.Draw(inside).rounded_rectangle((0, 0, WIDE * 4 - 1, high * 4 - 1), ROUND * 4, 255)
    phone.paste(screen.resize((WIDE, high), Image.LANCZOS), (EDGE, EDGE), inside.resize((WIDE, high), Image.LANCZOS))
    shape = Image.new("L", (phone.width * 4, phone.height * 4))
    ImageDraw.Draw(shape).rounded_rectangle((0, 0, phone.width * 4 - 1, phone.height * 4 - 1), (ROUND + EDGE) * 4, 255)
    out.paste(phone, (i * (phone.width + GAP), 0), shape.resize(phone.size, Image.LANCZOS))
out.save(ROOT / "docs/images/screens.png", optimize=True)
