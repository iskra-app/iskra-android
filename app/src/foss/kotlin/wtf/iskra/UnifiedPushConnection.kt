package wtf.iskra

import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

/** У каждого дистрибьютора свой токен. Адрес живёт ровно столько же, сколько регистрация. */
internal class UnifiedPushConnection(val distributor: String?, val token: String?, val endpoint: String?) {
    fun accepts(candidate: String?, sender: String?): Boolean =
        !distributor.isNullOrBlank() && !token.isNullOrBlank() && token == candidate &&
            (sender == null || sender == distributor)

    fun register(selected: String): UnifiedPushConnection {
        require(selected.isNotBlank())
        if (selected == distributor && !token.isNullOrBlank()) {
            if (endpoint == null || gateway(endpoint) != null) return this
            return UnifiedPushConnection(selected, token, null)
        }
        return UnifiedPushConnection(selected, UUID.randomUUID().toString(), null)
    }

    /** После выдачи адреса запоздалый отказ регистрации уже ничего не меняет. */
    fun revoked(registrationFailed: Boolean): UnifiedPushConnection =
        if (registrationFailed && endpoint != null) this else UnifiedPushConnection(distributor, null, null)

    companion object {
        private const val MAX_GATEWAY_RESPONSE = 8192

        /** Ответ шлюза — короткий документ. Длине из HTTP-заголовка не доверяем. */
        fun gatewayDocument(input: InputStream): String? {
            val buffer = ByteArray(MAX_GATEWAY_RESPONSE + 1)
            var size = 0
            while (size < buffer.size) {
                val read = input.read(buffer, size, buffer.size - size)
                if (read < 0) return buffer.decodeToString(0, size)
                if (read == 0) return null
                size += read
            }
            return null
        }

        /** Проверяем адрес до сохранения. В запрос к шлюзу не попадают путь и параметры подписки. */
        fun gateway(endpoint: String): String? {
            return try {
                val uri = URI(endpoint)
                if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank() ||
                    uri.rawUserInfo != null || uri.rawFragment != null || uri.rawAuthority.endsWith(':') ||
                    (uri.port != -1 && uri.port !in 1..65535)
                ) return null
                URI("https", null, uri.host, uri.port, "/_matrix/push/v1/notify", null, null).toASCIIString()
            } catch (_: URISyntaxException) {
                null
            }
        }
    }
}
