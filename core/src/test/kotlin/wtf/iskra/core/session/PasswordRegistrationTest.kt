package wtf.iskra.core.session

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PasswordRegistrationTest {
    private val invite = "m.login.registration_token"
    private val dummy = "m.login.dummy"

    private fun challenge(stages: List<String>, completed: List<String> = emptyList()) = HomeserverResponse(
        401, """{"session":"first","flows":[{"stages":${Json.encodeToString(stages)}}],"completed":${Json.encodeToString(completed)}}""",
    )

    @Test
    fun invitationThenDummy() = runTest {
        var calls = 0
        val name = PasswordRegistration.register("anna", "pass", "code") { body ->
            val json = Json.parseToJsonElement(body).jsonObject
            assertEquals(JsonPrimitive(true), json["inhibit_login"])
            val auth = json["auth"]?.jsonObject
            when (++calls) {
                1 -> {
                    assertNull(auth)
                    challenge(listOf(invite, dummy))
                }
                2 -> {
                    assertEquals(JsonPrimitive(invite), auth?.get("type"))
                    assertEquals(JsonPrimitive("code"), auth?.get("token"))
                    assertEquals(JsonPrimitive("first"), auth?.get("session"))
                    challenge(listOf(invite, dummy), listOf(invite))
                }
                else -> {
                    assertEquals(JsonPrimitive(dummy), auth?.get("type"))
                    assertNull(auth?.get("token"))
                    HomeserverResponse(200, """{"user_id":"@anna:example.org"}""")
                }
            }
        }
        assertEquals("@anna:example.org", name)
        assertEquals(3, calls)
    }

    @Test
    fun checksAreBounded() = runTest {
        suspend fun check(reply: HomeserverResponse, code: String, expected: RegistrationProblem, count: Int) {
            var calls = 0
            val error = assertFailsWith<RegistrationError> {
                PasswordRegistration.register("anna", "pass", code) { calls++; reply }
            }
            assertEquals(expected, error.problem)
            assertEquals(count, calls)
        }
        check(challenge(listOf(invite)), "", RegistrationProblem.CODE_REQUIRED, 1)
        check(challenge(listOf(invite)), "wrong", RegistrationProblem.INVALID_CODE, 2)
        check(challenge(listOf(dummy, "m.login.terms")), "", RegistrationProblem.UNSUPPORTED_CHECK, 1)
        check(HomeserverResponse(403, "{}"), "", RegistrationProblem.CLOSED, 1)
        check(HomeserverResponse(400, """{"errcode":"M_USER_IN_USE"}"""), "", RegistrationProblem.NAME_TAKEN, 1)
    }
}
