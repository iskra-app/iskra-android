package wtf.iskra

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnifiedPushConnectionTest {
    private val current = UnifiedPushConnection("distributor.first", "first-token", "https://push.invalid/subscription")

    @Test
    fun knownSenderAndConnectionTokenMustAgree() {
        assertTrue(current.accepts("first-token", "distributor.first"))
        assertTrue(current.accepts("first-token", null)) // Старые версии Android не передают пакет.
        assertFalse(current.accepts("first-token", "distributor.second"))
        assertFalse(current.accepts(null, "distributor.first"))
        assertFalse(current.accepts("other-token", "distributor.first"))
        assertFalse(UnifiedPushConnection(null, "first-token", null).accepts("first-token", null))
        assertFalse(UnifiedPushConnection("distributor.first", "", null).accepts("", null))
    }

    @Test
    fun restartingKeepsTheRegistrationButAutomaticReplacementStartsFresh() {
        val restored = current.register("distributor.first")
        assertEquals(current.token, restored.token)
        assertEquals(current.endpoint, restored.endpoint)
        val replacement = restored.register("distributor.second")
        assertNotNull(replacement.token)
        assertNotEquals(current.token, replacement.token)
        assertNull(replacement.endpoint)
        assertFalse(replacement.accepts(current.token, null))
        assertTrue(replacement.accepts(replacement.token, "distributor.second"))
    }

    @Test
    fun unregisterAndFailedRegistrationRetireTheToken() {
        val revoked = current.revoked(registrationFailed = false)
        assertNull(revoked.endpoint)
        assertFalse(revoked.accepts(current.token, "distributor.first"))
        val retry = revoked.register("distributor.first")
        assertNotEquals(current.token, retry.token)
        val failed = retry.revoked(registrationFailed = true)
        assertFalse(failed.accepts(retry.token, null))
        assertNotEquals(retry.token, failed.register("distributor.first").token)
    }

    @Test
    fun lateRegistrationFailureCannotRemoveAnAcceptedEndpoint() {
        val live = current.revoked(registrationFailed = true)
        assertEquals(current.endpoint, live.endpoint)
        assertTrue(live.accepts(current.token, null))
    }

    @Test
    fun gatewayOnlyUsesTheHttpsOrigin() {
        assertEquals(
            "https://push.invalid:8443/_matrix/push/v1/notify",
            UnifiedPushConnection.gateway("https://push.invalid:8443/topic?key=value"),
        )
        assertEquals(
            "https://[2001:db8::1]/_matrix/push/v1/notify",
            UnifiedPushConnection.gateway("HTTPS://[2001:db8::1]/path"),
        )
    }

    @Test
    fun gatewayDocumentHasABoundEvenWithoutALengthHeader() {
        val full = "x".repeat(8192)
        assertEquals(full, UnifiedPushConnection.gatewayDocument(full.byteInputStream()))
        val larger = (full + "tail").byteInputStream()
        assertNull(UnifiedPushConnection.gatewayDocument(larger))
        assertEquals(3, larger.available())
    }

    @Test
    fun invalidEndpointsAreNotRestoredOrQueried() {
        for (invalid in listOf(
            "", "relative", "https:/no-host", "http://push.invalid/subscription", "file:///path",
            "https://user@push.invalid/subscription", "https://push.invalid/topic#fragment",
            "https://push.invalid:0", "https://push.invalid:65536", "https://push.invalid:",
            "https://push.invalid/not a URL",
        )) {
            assertNull(UnifiedPushConnection.gateway(invalid))
            val saved = UnifiedPushConnection("distributor.first", "first-token", invalid)
            assertNull(saved.register("distributor.first").endpoint)
        }
    }
}
