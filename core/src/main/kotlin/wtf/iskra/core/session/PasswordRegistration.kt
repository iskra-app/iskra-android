package wtf.iskra.core.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import wtf.iskra.core.support.withTimeLimit
import kotlin.time.Duration.Companion.seconds

enum class RegistrationProblem { CLOSED, UNSUPPORTED_CHECK, CODE_REQUIRED, INVALID_CODE, NAME_TAKEN, REJECTED, INCOMPLETE }
class RegistrationError(val problem: RegistrationProblem) : Exception()

/** В FFI нет /register. Создаём только аккаунт, без токена и устройства. Входит затем обычный клиент SDK. */
internal object PasswordRegistration {
    private const val DUMMY = "m.login.dummy"
    private const val INVITATION = "m.login.registration_token"

    suspend fun post(http: OkHttpClient, server: String, body: String): HomeserverResponse = withTimeLimit(30.seconds) {
        val request = Request.Builder()
            .url(server.trimEnd('/') + "/_matrix/client/v3/register")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        // 307 и 308 могли бы унести пароль вместе с запросом.
        http.newBuilder().followRedirects(false).retryOnConnectionFailure(false).build().newCall(request).execute().use {
            HomeserverResponse(it.code, it.body?.string().orEmpty())
        }
    }

    /** Проверяем только после явного нажатия «Создать аккаунт». Каждый шаг UIA выполняем не более раза. */
    suspend fun register(username: String, password: String, code: String, send: suspend (String) -> HomeserverResponse): String {
        var auth: JsonObject? = null
        val attempted = mutableSetOf<String>()
        while (true) {
            val response = send(buildJsonObject {
                put("username", username)
                put("password", password)
                put("inhibit_login", true)
                auth?.let { put("auth", it) }
            }.toString())
            val data = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
            val id = data?.get("user_id")?.jsonPrimitive?.content
            if (response.status == 200 && id != null && id.startsWith("@") && ':' in id) return id
            when (data?.get("errcode")?.jsonPrimitive?.content) {
                "M_USER_IN_USE" -> throw RegistrationError(RegistrationProblem.NAME_TAKEN)
                "M_INVALID_USERNAME", "M_EXCLUSIVE", "M_WEAK_PASSWORD" -> throw RegistrationError(RegistrationProblem.REJECTED)
            }
            if (INVITATION in attempted && response.status in listOf(401, 403) && data?.containsKey("errcode") == true) {
                throw RegistrationError(RegistrationProblem.INVALID_CODE)
            }
            when (response.status) {
                403, 404, 405 -> throw RegistrationError(RegistrationProblem.CLOSED)
                400 -> throw RegistrationError(RegistrationProblem.REJECTED)
                401 -> Unit
                else -> throw RegistrationError(RegistrationProblem.INCOMPLETE)
            }
            val session = data?.get("session")?.jsonPrimitive?.content
            if (session.isNullOrBlank()) throw RegistrationError(RegistrationProblem.UNSUPPORTED_CHECK)
            val completed = data["completed"]?.jsonArray.orEmpty()
            val choices = data["flows"]?.jsonArray.orEmpty().map { flow ->
                flow.jsonObject["stages"]?.jsonArray.orEmpty().filterNot { it in completed }.map { it.jsonPrimitive.content }
            }.filter { it.isNotEmpty() && it.all { stage -> stage == DUMMY || stage == INVITATION } }
            val stage = (choices.firstOrNull { INVITATION !in it } ?: choices.firstOrNull())?.first()
                ?: throw RegistrationError(RegistrationProblem.UNSUPPORTED_CHECK)
            if (!attempted.add(stage)) {
                throw RegistrationError(if (stage == INVITATION) RegistrationProblem.INVALID_CODE else RegistrationProblem.INCOMPLETE)
            }
            auth = buildJsonObject {
                put("session", session)
                put("type", stage)
                if (stage == INVITATION) {
                    if (code.isBlank()) throw RegistrationError(RegistrationProblem.CODE_REQUIRED)
                    put("token", code)
                }
            }
        }
    }
}
