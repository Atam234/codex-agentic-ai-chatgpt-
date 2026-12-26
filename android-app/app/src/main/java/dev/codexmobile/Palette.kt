package dev.codexmobile

enum class Palette(
    val title: String, val style: Int,
    val bg: Int, val surface: Int, val slot: Int, val line: Int, val text: Int, val muted: Int, val accent: Int,
) {
    AMBER("01 / Amber", R.style.App_Amber, 0xFF120D07.toInt(), 0xFF221A10.toInt(), 0xFF0C0804.toInt(), 0xFF5E4C33.toInt(), 0xFFF7EEDF.toInt(), 0xFFB3A184.toInt(), 0xFFF2B84B.toInt()),
    ICE("02 / Ice", R.style.App_Ice, 0xFF08101B.toInt(), 0xFF13212B.toInt(), 0xFF070E18.toInt(), 0xFF3B5261.toInt(), 0xFFE6F1F6.toInt(), 0xFF8A9FAC.toInt(), 0xFF7FDBF2.toInt()),
    MOSS("03 / Moss", R.style.App_Moss, 0xFF07110C.toInt(), 0xFF12221A.toInt(), 0xFF050C08.toInt(), 0xFF395A47.toInt(), 0xFFE5F4EA.toInt(), 0xFF87A694.toInt(), 0xFF8EE59B.toInt());

    val danger get() = 0xFFFF8F80.toInt()
}

/** Colours of the palette in use. */
val tone: Palette get() = Settings.palette
