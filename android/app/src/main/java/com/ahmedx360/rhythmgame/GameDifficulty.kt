package com.ahmedx360.rhythmgame

enum class GameDifficulty(
    val displayName: String,
    val hitWindow: Double,
    val missWindow: Double,
    val perfectWindow: Double,
    val greatWindow: Double,
    val releaseWindow: Double
) {
    EASY("EASY", 0.25, 0.27, 0.11, 0.19, 0.23),
    NORMAL("NORMAL", 0.19, 0.20, 0.075, 0.135, 0.18),
    HARD("HARD", 0.12, 0.14, 0.045, 0.085, 0.11)
}

enum class GameTheme(
    val displayName: String,
    val backgroundTop: Int,
    val backgroundBottom: Int,
    val roadTop: Int,
    val roadBottom: Int,
    val orbHighlight: Int,
    val orbMid: Int,
    val orbDeep: Int,
    val laneLeft: Int,
    val laneMiddle: Int,
    val laneRight: Int,
    val accent: Int
) {
    GALAXY(
        "GALAXY",
        0xFF280B42.toInt(), 0xFF0D071D.toInt(),
        0xFF34234B.toInt(), 0xFF10121F.toInt(),
        0xFFFFE9FF.toInt(), 0xFFE35BFF.toInt(), 0xFF5721A5.toInt(),
        0xFF8DADFF.toInt(), 0xFFCE8CFF.toInt(), 0xFFF28CFF.toInt(),
        0xFFD66AFF.toInt()
    ),
    NEON(
        "NEON",
        0xFF071A3D.toInt(), 0xFF020814.toInt(),
        0xFF172B4D.toInt(), 0xFF09111F.toInt(),
        0xFFE5FFFF.toInt(), 0xFF34E9FF.toInt(), 0xFF075A99.toInt(),
        0xFF58E8FF.toInt(), 0xFF7EFFD1.toInt(), 0xFF9FA4FF.toInt(),
        0xFF4DEBFF.toInt()
    ),
    OCEAN(
        "OCEAN",
        0xFF073B52.toInt(), 0xFF04131F.toInt(),
        0xFF19465C.toInt(), 0xFF071923.toInt(),
        0xFFE2FFFF.toInt(), 0xFF43D6C8.toInt(), 0xFF08718A.toInt(),
        0xFF54CFF5.toInt(), 0xFF56E6CC.toInt(), 0xFF91B9FF.toInt(),
        0xFF48E1D4.toInt()
    ),
    SUNSET(
        "SUNSET",
        0xFF4B1740.toInt(), 0xFF1B0C1F.toInt(),
        0xFF4B2A45.toInt(), 0xFF1E1422.toInt(),
        0xFFFFF0DF.toInt(), 0xFFFF9A67.toInt(), 0xFF9C315D.toInt(),
        0xFFFFB36F.toInt(), 0xFFFF83AD.toInt(), 0xFFC78BFF.toInt(),
        0xFFFFA06B.toInt()
    );

    companion object {
        fun fromName(value: String?): GameTheme =
            entries.firstOrNull { it.name.equals(value, true) } ?: GALAXY
    }
}
