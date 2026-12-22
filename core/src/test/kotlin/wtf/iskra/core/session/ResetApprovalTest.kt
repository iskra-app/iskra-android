package wtf.iskra.core.session

import org.matrix.rustcomponents.sdk.AuthData
import org.matrix.rustcomponents.sdk.AuthDataPasswordDetails
import org.matrix.rustcomponents.sdk.CrossSigningResetAuthType
import org.matrix.rustcomponents.sdk.OAuthCrossSigningResetInfo
import org.matrix.rustcomponents.sdk.UiaaCrossSigningResetInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ResetApprovalTest {
    private val user = "@alice:example.invalid"
    private val password = CrossSigningResetAuthType.Uiaa(UiaaCrossSigningResetInfo("password-challenge"))
    private val browser = CrossSigningResetAuthType.OAuth(
        OAuthCrossSigningResetInfo("https://example.invalid/approve", "browser-challenge"),
    )

    @Test
    fun passwordAndBrowserApprovalUseTheirOwnChallenge() {
        assertEquals(
            AuthData.Password(AuthDataPasswordDetails(user, "fixture", "password-challenge")),
            password.resetApproval("fixture", user),
        )
        assertEquals(AuthData.OAuth("browser-challenge"), browser.resetApproval(null, user))
    }

    @Test
    fun missingOrMismatchedProofIsRefused() {
        val empty = CrossSigningResetAuthType.Uiaa(UiaaCrossSigningResetInfo(""))
        assertFailsWith<RecoveryStore.StartOverFailed> { empty.resetApproval("fixture", user) }
        assertFailsWith<RecoveryStore.StartOverFailed> { password.resetApproval(null, user) }
        assertFailsWith<RecoveryStore.StartOverFailed> { browser.resetApproval("fixture", user) }
    }
}
