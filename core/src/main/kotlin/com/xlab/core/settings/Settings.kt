package com.xlab.core.settings

import java.io.StringReader
import java.util.Properties

sealed interface Kind {
    data object Toggle : Kind
    data class Choice(val options: List<Pair<String, String>>) : Kind
    data class Slider(val from: Float, val to: Float, val whole: Boolean = false) : Kind
    /** Stored for the app itself, not shown as a row. */
    data object Hidden : Kind
}

data class Spec(
    val key: String,
    val section: String,
    val title: String,
    val help: String,
    val default: String,
    val kind: Kind,
) {
    fun accepts(value: String): Boolean = when (kind) {
        Kind.Toggle -> value == "true" || value == "false"
        is Kind.Choice -> kind.options.any { it.first == value }
        is Kind.Slider -> value.toFloatOrNull()?.let { it in kind.from..kind.to } == true
        Kind.Hidden -> true
    }
}

object Keys {
    const val ASPECT = "aspect"
    const val QUALITY = "quality"
    const val KEEP_ORIGINAL = "keepOriginal"
    const val PHONE_SHARPEN = "phoneSharpen"
    const val PHONE_NOISE = "phoneNoise"
    const val SHARPEN = "sharpen"
    const val DENOISE = "denoise"
    const val RAW_CONTRAST = "rawContrast"
    const val FACES = "faces"
    const val WARM = "warm"
    const val HDR_STRENGTH = "hdrStrength"
    const val HDR_FRAMES = "hdrBurst"
    const val NIGHT_FRAMES = "nightFrames"
    const val NIGHT_EXPOSURE = "nightExposure"
    const val NIGHT_BRIGHTNESS = "nightBrightness"
    const val NIGHT_LAMP = "nightLamp"
    const val GLOW = "glow"
    const val LEAK = "leak"
    const val BORDER = "border"
    const val DATE = "date"
    const val TUNE_RED = "tuneRed"
    const val TUNE_GREEN = "tuneGreen"
    const val TUNE_BLUE = "tuneBlue"
    const val TUNE_BRIGHTNESS = "tuneBrightness"
    const val TUNE_SATURATION = "tuneSaturation"
    const val GRID = "grid"
    const val LEVEL = "level"
    const val VOLUME = "volume"
    const val SOUND = "sound"
    const val HAPTIC = "haptic"
    const val REMEMBER_MODE = "rememberMode"
    const val SHOW_FLASH = "showFlash"
    const val SHOW_TIMER = "showTimer"
    const val SHOW_ASPECT = "showAspect"
    const val SHOW_EXPOSURE = "showExposure"
    const val SHOW_MODES = "showModes"
    const val HAND = "hand"
    const val KEEP_AWAKE = "keepAwake"
    const val PATTERN = "sensorPattern"
    const val TEST_MODE = "testMode"
    const val DEFAULT_LOOK = "defaultLook"
    const val HIDDEN_LOOKS = "hiddenLooks"
    const val FAVOURITES = "favourites"
    const val SHOW_ZOOM = "showZoom"
    const val MODE = "mode"
    const val FLASH = "flash"
    const val TIMER = "timer"
    const val EDIT_HISTOGRAM = "editHistogram"
    /** The colors of the photo that was edited last. */
    const val LAST_EDIT = "lastEdit"
}

private fun toggle(key: String, section: String, title: String, help: String, on: Boolean) =
    Spec(key, section, title, help, on.toString(), Kind.Toggle)

private fun slider(key: String, section: String, title: String, help: String, default: Float, from: Float, to: Float, whole: Boolean = false) =
    Spec(key, section, title, help, if (whole) default.toInt().toString() else default.toString(), Kind.Slider(from, to, whole))

private fun choice(key: String, section: String, title: String, help: String, default: String, vararg options: Pair<String, String>) =
    Spec(key, section, title, help, default, Kind.Choice(options.toList()))

private fun hidden(key: String, default: String) = Spec(key, "", "", "", default, Kind.Hidden)

val specs: List<Spec> = listOf(
    choice(Keys.ASPECT, "Photo", "Shape", "4:3 uses the whole sensor. Other shapes crop it.", "4:3", "4:3" to "4:3", "3:2" to "3:2", "16:9" to "16:9", "1:1" to "1:1"),
    slider(Keys.QUALITY, "Photo", "JPEG quality", "Higher keeps more detail and makes bigger files.", 97f, 70f, 100f, whole = true),
    toggle(Keys.KEEP_ORIGINAL, "Photo", "Keep the original", "Keeps a copy without the look in Download/Xlab/Originals, so you can change the film later. It does not show up in your gallery.", true),

    choice(Keys.PHONE_SHARPEN, "Processing", "Phone sharpening", "What the camera chip does to Normal photos before Xlab sees them. Off avoids crunchy leaves.", "off", "off" to "Off", "fast" to "Light", "hq" to "Strong"),
    choice(Keys.PHONE_NOISE, "Processing", "Phone noise reduction", "What the camera chip does to Normal photos.", "hq", "off" to "Off", "fast" to "Light", "hq" to "Best"),
    slider(Keys.SHARPEN, "Processing", "Xlab sharpening", "Fine sharpening applied last, on every photo Xlab took.", 0.25f, 0f, 1f),
    slider(Keys.DENOISE, "Processing", "Xlab noise reduction", "For HDR, Night and Manual photos. Too much looks like plastic.", 0.6f, 0f, 1f),
    slider(Keys.RAW_CONTRAST, "Processing", "Xlab contrast", "Contrast before the film is applied, for HDR, Night and Manual photos.", 0.3f, 0f, 1f),
    toggle(Keys.FACES, "Processing", "Light faces well", "For HDR, Night and Manual. Finds faces and keeps them from coming out black or white. Only where they are, never who, and nothing leaves the phone.", true),
    toggle(Keys.PATTERN, "Processing", "Remove sensor noise", "For HDR, Night and Manual. Takes out the grain that sits in the same places in dark photos. Needs \"Measure sensor noise\" once, at the end of the settings.", true),
    toggle(Keys.WARM, "Processing", "Keep warm light warm", "Leaves some of the golden color of lamps in a photo. Off makes white walls white in any light. Normal photos and the live picture stay as the phone makes them.", true),

    slider(Keys.HDR_STRENGTH, "HDR and Night", "HDR strength", "How far dark areas are lifted. High values look unnatural.", 0.5f, 0f, 1f),
    slider(Keys.HDR_FRAMES, "HDR and Night", "HDR frames", "One short frame keeps the sky, the others clean the shadows. More frames mean more heat and a longer wait.", 4f, 3f, 8f, whole = true),
    slider(Keys.NIGHT_FRAMES, "HDR and Night", "Night frames", "More frames mean less noise and a longer wait.", 10f, 4f, 15f, whole = true),
    choice(Keys.NIGHT_EXPOSURE, "HDR and Night", "Longest night frame", "By itself takes long frames only while you and the phone hold still. Longer is cleaner but blurs what moves.", "auto", "auto" to "By itself", "17" to "1/60", "33" to "1/30", "67" to "1/15", "125" to "1/8"),
    slider(Keys.NIGHT_BRIGHTNESS, "HDR and Night", "Night brightness", "In stops, compared with what the phone measures.", 0.3f, -1f, 2f),
    toggle(Keys.NIGHT_LAMP, "HDR and Night", "Keep lamps at night", "With a lamp in view, Night takes every frame a stop darker, so the lamp keeps its shape. A little more grain in deep shade.", true),

    slider(Keys.GLOW, "Film extras", "Film glow", "The red glow around lamps and bright windows that real film has. How much depends on the film. Used when you edit a photo.", 1f, 0f, 1.5f),
    choice(Keys.LEAK, "Film extras", "Light leak", "Warm light from one side, different in every photo. Used when you edit a photo.", "off", "off" to "Off", "soft" to "Soft", "strong" to "Strong"),
    choice(Keys.BORDER, "Film extras", "Border", "Added around the photo, so nothing is hidden. Used when you edit a photo.", "none", "none" to "None", "white" to "White", "black" to "Black"),
    toggle(Keys.DATE, "Film extras", "Date", "Prints the date in orange into the lower right corner. Used when you edit a photo.", false),

    slider(Keys.TUNE_RED, "Phone tuning", "Red", "Corrects HDR, Night, Manual and edited photos before the film.", 0f, -0.3f, 0.3f),
    slider(Keys.TUNE_GREEN, "Phone tuning", "Green", "Corrects HDR, Night, Manual and edited photos before the film.", 0f, -0.3f, 0.3f),
    slider(Keys.TUNE_BLUE, "Phone tuning", "Blue", "Corrects HDR, Night, Manual and edited photos before the film.", 0f, -0.3f, 0.3f),
    slider(Keys.TUNE_BRIGHTNESS, "Phone tuning", "Brightness", "Lifts or lowers midtones of HDR, Night, Manual and edited photos.", 0f, -0.3f, 0.3f),
    slider(Keys.TUNE_SATURATION, "Phone tuning", "Saturation", "Color strength for HDR, Night, Manual and edited photos.", 1f, 0.5f, 1.5f),

    toggle(Keys.GRID, "Shooting", "Grid", "Thirds lines over the picture.", false),
    toggle(Keys.LEVEL, "Shooting", "Level", "A line that turns yellow when the phone is straight.", true),
    choice(Keys.VOLUME, "Shooting", "Volume buttons", "What they do while the camera is open.", "shutter", "shutter" to "Shutter", "exposure" to "Exposure", "volume" to "Volume"),
    toggle(Keys.SOUND, "Shooting", "Shutter sounds", "A beep to hold still, then a click once the photo is taken and you can move. The timer beeps too.", true),
    toggle(Keys.HAPTIC, "Shooting", "Shutter vibration", "One tap to hold still, another once you can move.", true),
    toggle(Keys.REMEMBER_MODE, "Shooting", "Remember mode, flash and timer", "Otherwise the camera opens in Normal with both off.", false),

    toggle(Keys.SHOW_MODES, "Screen", "Normal, RAW, HDR, Night and Manual", "Show the choice of photo above the shutter.", true),
    toggle(Keys.SHOW_FLASH, "Screen", "Flash button", "Show it above the picture.", true),
    toggle(Keys.SHOW_TIMER, "Screen", "Timer button", "Show it above the picture.", true),
    toggle(Keys.SHOW_ASPECT, "Screen", "Shape button", "Show it above the picture.", true),
    toggle(Keys.SHOW_ZOOM, "Screen", "Zoom buttons", "Show 1x and 2x on the picture. Pinching works without them too.", true),
    toggle(Keys.SHOW_EXPOSURE, "Screen", "Exposure slider", "Appears over the picture when you tap to focus.", true),
    choice(Keys.HAND, "Screen", "Shutter position", "Move it toward your thumb.", "center", "left" to "Left", "center" to "Center", "right" to "Right"),
    toggle(Keys.KEEP_AWAKE, "Screen", "Keep the screen on", "While the camera is open.", true),

    toggle(
        Keys.TEST_MODE, "Testing", "Test mode",
        "Writes how each photo was taken into the photo itself. HDR and Night also save a small sensor file in Download/Xlab, ending in _TEST.dng.bin. It does not show up in your gallery. Used to tune the app.", true,
    ),

    hidden(Keys.DEFAULT_LOOK, "neutral"),
    hidden(Keys.HIDDEN_LOOKS, ""),
    hidden(Keys.EDIT_HISTOGRAM, "false"),
    hidden(Keys.LAST_EDIT, ""),
    hidden(Keys.FAVOURITES, ""),
    Spec(Keys.MODE, "", "", "", "photo", Kind.Choice(listOf("photo" to "Normal", "raw" to "RAW", "hdr" to "HDR", "night" to "Night", "manual" to "Manual"))),
    Spec(Keys.FLASH, "", "", "", "off", Kind.Choice(listOf("off" to "Off", "auto" to "Auto", "on" to "On"))),
    Spec(Keys.TIMER, "", "", "", "0", Kind.Choice(listOf("0" to "Off", "3" to "3 s", "10" to "10 s"))),
)

private val byKey = specs.associateBy { it.key }

/** Only values that differ from the defaults are kept. */
@ConsistentCopyVisibility
data class Settings private constructor(private val changed: Map<String, String>) {
    constructor() : this(emptyMap())

    fun text(key: String): String = changed[key] ?: byKey.getValue(key).default
    fun on(key: String): Boolean = text(key) == "true"
    fun number(key: String): Float = text(key).toFloat()

    fun with(key: String, value: String): Settings {
        val spec = byKey[key] ?: return this
        if (!spec.accepts(value)) return this
        return Settings(if (value == spec.default) changed - key else changed + (key to value))
    }

    /** The looks to show first, in the order they were marked. */
    fun favourites(): List<String> = text(Keys.FAVOURITES).split(",").filter { it.isNotBlank() }

    fun withFavourite(id: String, on: Boolean): Settings =
        with(Keys.FAVOURITES, (if (!on) favourites() - id else if (id in favourites()) favourites() else favourites() + id).joinToString(","))

    /** What is different from a fresh install, on one line. The last edit says nothing about how a photo is taken. */
    fun changes(): String = specs.filter { it.key in changed && it.key != Keys.LAST_EDIT }.joinToString(" ") { "${it.key}=${text(it.key)}" }

    fun toText(): String = specs.joinToString("") { "${it.key}=${text(it.key).replace("\\", "\\\\").replace("\n", " ")}\n" }
}

fun parseSettings(text: String): Settings {
    val p = Properties()
    runCatching { p.load(StringReader(text)) }
    return p.stringPropertyNames().fold(Settings()) { s, key -> s.with(key, p.getProperty(key).trim()) }
}

fun searchSpecs(query: String): List<Spec> = specs.filter {
    it.section.isNotEmpty() && (it.title.contains(query, true) || it.help.contains(query, true) || it.section.contains(query, true))
}
