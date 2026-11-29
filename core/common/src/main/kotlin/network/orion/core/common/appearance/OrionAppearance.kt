package network.orion.core.common.appearance

enum class OrionDisplayMode { DARK, LIGHT, SYSTEM }
enum class OrionPalette { GRAPHITE, BLACK, BLUE, ROSE, GREEN, VIOLET, AMBER, TURQUOISE, CORAL }
enum class OrionMaterial { FILMS, CLOUDS }

/** A palette, the brightness of the screen and the animated material are independent choices. */
data class OrionAppearance(
    val mode: OrionDisplayMode = OrionDisplayMode.DARK,
    val palette: OrionPalette = OrionPalette.GRAPHITE,
    val material: OrionMaterial = OrionMaterial.FILMS,
) {
    companion object {
        fun fromStored(mode: String?, palette: String?, material: String?) = OrionAppearance(
            OrionDisplayMode.entries.find { it.name == mode } ?: OrionDisplayMode.DARK,
            OrionPalette.entries.find { it.name == palette } ?: OrionPalette.GRAPHITE,
            OrionMaterial.entries.find { it.name == material } ?: OrionMaterial.FILMS,
        )
    }
}
