package wtf.iskra.features.signin

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import wtf.iskra.core.transport.BridgeCheck
import wtf.iskra.core.transport.TunnelSettings
import wtf.iskra.core.transport.TunnelStatus
import wtf.iskra.design.AppearanceMode
import wtf.iskra.design.IskraTheme
import wtf.iskra.features.settings.ConnectionHooks
import wtf.iskra.features.settings.bridgeCheckUrl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ru-w390dp-h844dp-xhdpi")
class SignInConnectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun checkRequiresARemoteHttpsServer() {
        assertEquals("https://example.org", bridgeCheckUrl(" example.org "))
        for (invalid in listOf("", "http://example.org", "localhost", "https://127.0.0.1", "user@example.org", "bad host")) {
            assertNull(bridgeCheckUrl(invalid))
        }
    }

    @Test
    fun configureAndCheckBeforeSignIn() {
        val settings = TunnelSettings(ApplicationProvider.getApplicationContext<Context>())
        val requests = mutableListOf<String>()
        val hooks = ConnectionHooks(settings, { TunnelStatus.Off }, { "device-key" }) { _, _, server ->
            requests += server
            BridgeCheck.Outcome.Reachable(42)
        }
        compose.setContent {
            IskraTheme(appearance = AppearanceMode.LIGHT) { ConnectionOptions(hooks, "") }
        }
        compose.onNodeWithContentDescription("Соединение").performClick()
        compose.onNodeWithText("Через мост").performClick()
        val publicKey = requireNotNull(TunnelSettings.bridgeKeyOf(TunnelSettings.DEFAULT_ADDRESS))
        compose.onNodeWithText(TunnelSettings.DEFAULT_ADDRESS).performTextReplacement(publicKey)
        compose.waitForIdle()
        assertEquals(publicKey, settings.address.value)
        compose.onNodeWithText("device-key").assertExists()
        compose.onNodeWithText("matrix.org").performScrollTo().performTextReplacement("example.org")
        assertTrue(requests.isEmpty())
        compose.onNodeWithText("Проверить мост").performScrollTo().performClick()
        compose.onNodeWithText("Мост ответил, сервер на месте: 42 мс").assertExists()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.waitForIdle()
        assertTrue(settings.asksForBridge)
        assertEquals(listOf("https://example.org"), requests)
    }
}
