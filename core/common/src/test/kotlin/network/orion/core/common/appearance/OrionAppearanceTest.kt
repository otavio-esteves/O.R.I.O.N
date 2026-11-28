package network.orion.core.common.appearance

import org.junit.Assert.assertEquals
import org.junit.Test

class OrionAppearanceTest {
    @Test fun olderInstallsAndUnknownPreferencesFallBackIndependently() {
        assertEquals(OrionAppearance(), OrionAppearance.fromStored(null, null, null))
        assertEquals(OrionAppearance(OrionDisplayMode.SYSTEM, OrionPalette.BLACK, OrionMaterial.FILMS),
            OrionAppearance.fromStored("SYSTEM", "BLACK", "future material"))
        assertEquals(OrionAppearance(OrionDisplayMode.DARK, OrionPalette.GRAPHITE, OrionMaterial.CLOUDS),
            OrionAppearance.fromStored("future mode", "future palette", "CLOUDS"))
    }
}
