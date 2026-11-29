package network.orion.feature.settings

import androidx.compose.ui.graphics.Color
import network.orion.core.common.appearance.OrionPalette

data class OrionPaletteColors(
    val background: Color, val paper: Color, val surface: Color, val border: Color,
    val text: Color, val muted: Color, val accent: Color,
    val core: Color, val hot: Color, val mid: Color, val dim: Color, val plate: Color,
)

private val palettes = mapOf(
    OrionPalette.GRAPHITE to Pair(
        OrionPaletteColors(
            Color(0xFF101214), Color(0xFF191C20), Color(0xFF212528), Color(0xFF788083),
            Color(0xFFF2F3EF), Color(0xFFB5BDC0), Color(0xFFD1DBD7),
            Color(0xFFF7F8EF), Color(0xFFD3DED8), Color(0xFF8FA3A1), Color(0xFF49595E), Color(0xFF3A4243),
        ),
        OrionPaletteColors(
            Color(0xFFF5F6F4), Color(0xFFEDEFEC), Color(0xFFFCFDFB), Color(0xFF777F7D),
            Color(0xFF171B1B), Color(0xFF505957), Color(0xFF344744),
            Color(0xFF152A26), Color(0xFF2C4B45), Color(0xFF6C8680), Color(0xFFA7B7B2), Color(0xFF3A4243),
        ),
    ),
    OrionPalette.BLACK to Pair(
        OrionPaletteColors(
            Color(0xFF000000), Color(0xFF000000), Color(0xFF0E0E0E), Color(0xFF858585),
            Color(0xFFFAFAFA), Color(0xFFA7A7A7), Color(0xFFE5E5E5),
            Color(0xFFFFFFFF), Color(0xFFDFDFDF), Color(0xFF999999), Color(0xFF515151), Color(0xFF282828),
        ),
        OrionPaletteColors(
            Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0xFFFAFAFA), Color(0xFF777777),
            Color(0xFF090909), Color(0xFF525252), Color(0xFF191919),
            Color(0xFF111111), Color(0xFF363636), Color(0xFF797979), Color(0xFFB0B0B0), Color(0xFF171717),
        ),
    ),
    OrionPalette.BLUE to Pair(
        OrionPaletteColors(
            Color(0xFF0B1523), Color(0xFF101F33), Color(0xFF172A40), Color(0xFF708BA6),
            Color(0xFFEDF4FF), Color(0xFFB4C8DF), Color(0xFFA1CCFF),
            Color(0xFFE0F4FF), Color(0xFF91CAFF), Color(0xFF538FCA), Color(0xFF315476), Color(0xFF2555A5),
        ),
        OrionPaletteColors(
            Color(0xFFF1F6FD), Color(0xFFE8F0FA), Color(0xFFF9FCFF), Color(0xFF6C819B),
            Color(0xFF142235), Color(0xFF445B73), Color(0xFF225590),
            Color(0xFF133155), Color(0xFF285B93), Color(0xFF5D8AB9), Color(0xFFA5BDDD), Color(0xFF2555A5),
        ),
    ),
    OrionPalette.ROSE to Pair(
        OrionPaletteColors(
            Color(0xFF21131B), Color(0xFF2E1926), Color(0xFF382330), Color(0xFFA07C91),
            Color(0xFFFFF0F5), Color(0xFFD2B8C7), Color(0xFFF5AECA),
            Color(0xFFFFECF0), Color(0xFFFFAFCC), Color(0xFFC37399), Color(0xFF78455D), Color(0xFF923555),
        ),
        OrionPaletteColors(
            Color(0xFFFCF3F5), Color(0xFFF7E9EE), Color(0xFFFFF9FA), Color(0xFF997488),
            Color(0xFF301A25), Color(0xFF6F4C5A), Color(0xFF913451),
            Color(0xFF492132), Color(0xFF8A3B60), Color(0xFFB56E91), Color(0xFFD7ACBD), Color(0xFF913451),
        ),
    ),
    OrionPalette.GREEN to Pair(
        OrionPaletteColors(
            Color(0xFF0C1916), Color(0xFF11251E), Color(0xFF1C3028), Color(0xFF759384),
            Color(0xFFEDF7EE), Color(0xFFB3CBBB), Color(0xFF9ADEBA),
            Color(0xFFE7FFDF), Color(0xFF9AE9B9), Color(0xFF5AA98B), Color(0xFF346A58), Color(0xFF286746),
        ),
        OrionPaletteColors(
            Color(0xFFF1F7F1), Color(0xFFE6EFE7), Color(0xFFF9FCF8), Color(0xFF6C8878),
            Color(0xFF17291F), Color(0xFF435D4D), Color(0xFF286647),
            Color(0xFF1D3A2D), Color(0xFF377954), Color(0xFF729A78), Color(0xFFA7BFA9), Color(0xFF286746),
        ),
    ),
    OrionPalette.VIOLET to Pair(
        OrionPaletteColors(
            Color(0xFF191423), Color(0xFF241B33), Color(0xFF30263E), Color(0xFF9581A7),
            Color(0xFFF8F0FF), Color(0xFFC9BADB), Color(0xFFD3B0FF),
            Color(0xFFF6EAFF), Color(0xFFD5B4FF), Color(0xFF9E77CA), Color(0xFF65527C), Color(0xFF6943A5),
        ),
        OrionPaletteColors(
            Color(0xFFF7F3FC), Color(0xFFEFE9F7), Color(0xFFFCF9FF), Color(0xFF88799B),
            Color(0xFF271B34), Color(0xFF61546F), Color(0xFF694399),
            Color(0xFF382549), Color(0xFF704996), Color(0xFF9B79B4), Color(0xFFCBB9D9), Color(0xFF6943A5),
        ),
    ),
    OrionPalette.AMBER to Pair(
        OrionPaletteColors(
            Color(0xFF1A160E), Color(0xFF241E13), Color(0xFF302819), Color(0xFF92805E),
            Color(0xFFF9F2DF), Color(0xFFD6C6A1), Color(0xFFEAC383),
            Color(0xFFFFF5D8), Color(0xFFF4CE84), Color(0xFFC29857), Color(0xFF7B643B), Color(0xFF76531E),
        ),
        OrionPaletteColors(
            Color(0xFFFAF6EC), Color(0xFFF2EAD9), Color(0xFFFFFBF2), Color(0xFF8C7B5D),
            Color(0xFF30291C), Color(0xFF6A5940), Color(0xFF795218),
            Color(0xFF47321B), Color(0xFF8E611F), Color(0xFFB8914F), Color(0xFFDAC59B), Color(0xFF795218),
        ),
    ),
    OrionPalette.TURQUOISE to Pair(
        OrionPaletteColors(
            Color(0xFF0A191C), Color(0xFF102429), Color(0xFF193138), Color(0xFF6E939B),
            Color(0xFFEBF8F7), Color(0xFFADCED0), Color(0xFF8CDADB),
            Color(0xFFDBFFFF), Color(0xFF8DE1E0), Color(0xFF54AAA9), Color(0xFF376E73), Color(0xFF1A636B),
        ),
        OrionPaletteColors(
            Color(0xFFEEF8F7), Color(0xFFE3F1EF), Color(0xFFF8FCFB), Color(0xFF68898A),
            Color(0xFF162C30), Color(0xFF405F62), Color(0xFF196369),
            Color(0xFF17393B), Color(0xFF307879), Color(0xFF70A6A2), Color(0xFFABD0C9), Color(0xFF196369),
        ),
    ),
    OrionPalette.CORAL to Pair(
        OrionPaletteColors(
            Color(0xFF201611), Color(0xFF2B1D17), Color(0xFF382820), Color(0xFFA28675),
            Color(0xFFFBF1E9), Color(0xFFDBBEAE), Color(0xFFF7B294),
            Color(0xFFFFF0DD), Color(0xFFFFB897), Color(0xFFC78163), Color(0xFF805641), Color(0xFF93472E),
        ),
        OrionPaletteColors(
            Color(0xFFFCF4ED), Color(0xFFF7EAE0), Color(0xFFFFFAF5), Color(0xFF967B68),
            Color(0xFF32231C), Color(0xFF6D5243), Color(0xFF92442B),
            Color(0xFF4A2D22), Color(0xFF965238), Color(0xFFBC8164), Color(0xFFDFB6A1), Color(0xFF92442B),
        ),
    ),
)
fun OrionPalette.colors(dark: Boolean): OrionPaletteColors = palettes.getValue(this).let { if (dark) it.first else it.second }
