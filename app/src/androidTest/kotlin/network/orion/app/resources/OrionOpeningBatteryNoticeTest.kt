package network.orion.app.resources

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import network.orion.app.MainActivity
import org.junit.Rule
import org.junit.Test

class OrionOpeningBatteryNoticeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun noticeAllowsChatAndReturnsOnlyAfterLeavingTheApp() {
        val scenario = compose.activityRule.scenario
        val text = "Usar o O.R.I.O.N. pode fazer a bateria acabar mais rápido."
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("Escrever").performTouchInput { click() }
        compose.onNodeWithTag("orion_chat").assertIsDisplayed()
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText(text).assertDoesNotExist()
        scenario.recreate()
        compose.onNodeWithText(text).assertDoesNotExist()
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
