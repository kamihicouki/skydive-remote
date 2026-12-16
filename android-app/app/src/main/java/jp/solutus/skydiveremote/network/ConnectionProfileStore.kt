package jp.solutus.skydiveremote.network

import android.content.SharedPreferences
import java.util.UUID

data class ConnectionProfile(
    val id: String,
    val name: String,
    val endpoint: String,
    val token: String = "",
    val preferMobilePreset: Boolean = false,
    val lastConnectedAtMs: Long = 0L
)

/**
 * Pure Kotlin JSON encoder/decoder for [ConnectionProfile] lists.
 * Avoids Android's `org.json` stub so JVM JUnit4 unit tests run cleanly without Robolectric.
 */
object ConnectionProfileCodec {

    fun encode(profiles: List<ConnectionProfile>): String {
        val sb = StringBuilder()
        sb.append('[')
        profiles.forEachIndexed { index, profile ->
            if (index > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":"); appendJsonString(sb, profile.id)
            sb.append(",\"name\":"); appendJsonString(sb, profile.name)
            sb.append(",\"endpoint\":"); appendJsonString(sb, profile.endpoint)
            sb.append(",\"token\":"); appendJsonString(sb, profile.token)
            sb.append(",\"preferMobilePreset\":").append(profile.preferMobilePreset)
            sb.append(",\"lastConnectedAtMs\":").append(profile.lastConnectedAtMs)
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun decode(json: String?): List<ConnectionProfile> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val parser = JsonParser(json)
            val root = parser.parseValue() as? List<*> ?: return emptyList()
            root.mapNotNull { entry ->
                val obj = entry as? Map<*, *> ?: return@mapNotNull null
                val id = (obj["id"] as? String)?.trim().orEmpty()
                val endpoint = (obj["endpoint"] as? String)?.trim().orEmpty()
                if (id.isEmpty() || endpoint.isEmpty()) return@mapNotNull null
                val name = (obj["name"] as? String)?.trim().orEmpty().ifEmpty { endpoint }
                val token = (obj["token"] as? String).orEmpty()
                val preferMobilePreset = (obj["preferMobilePreset"] as? Boolean) ?: false
                val lastConnectedAtMs = when (val raw = obj["lastConnectedAtMs"]) {
                    is Number -> raw.toLong()
                    is String -> raw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                ConnectionProfile(
                    id = id,
                    name = name,
                    endpoint = endpoint,
                    token = token,
                    preferMobilePreset = preferMobilePreset,
                    lastConnectedAtMs = lastConnectedAtMs
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '[' -> parseArray()
                '{' -> parseObject()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) {
                                    throw IllegalArgumentException("Truncated unicode escape")
                                }
                                val hex = src.substring(pos, pos + 4)
                                val codePoint = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode escape: $hex")
                                sb.append(codePoint.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (!src.startsWith(expected, startIndex = pos)) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos += expected.length
            return result
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? = if (pos < src.length) src[pos] else null

        private fun expect(ch: Char) {
            if (pos >= src.length || src[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at $pos")
            }
            pos++
        }
    }
}

/**
 * Persists named LAN/Tailscale connection profiles in [SharedPreferences] and builds
 * deduplicated fallback connection candidate lists.
 */
class ConnectionProfileStore(
    private val prefs: SharedPreferences
) {
    fun listProfiles(): List<ConnectionProfile> {
        val raw = prefs.getString(PREF_KEY_PROFILES, null)
        return sortProfiles(ConnectionProfileCodec.decode(raw))
    }

    fun getProfile(id: String): ConnectionProfile? =
        listProfiles().firstOrNull { it.id == id }

    fun upsert(profile: ConnectionProfile): List<ConnectionProfile> {
        val updated = upsertInList(listProfiles(), profile)
        save(updated)
        return updated
    }

    fun delete(id: String): List<ConnectionProfile> {
        val updated = deleteFromList(listProfiles(), id)
        save(updated)
        return updated
    }

    fun recordSuccessfulConnection(
        endpoint: String,
        token: String = "",
        defaultName: String = "",
        preferMobilePreset: Boolean? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ConnectionProfile {
        val cleanEndpoint = endpoint.trim()
        val cleanToken = token.trim()
        val targetKey = canonicalEndpointKey(cleanEndpoint)

        val current = listProfiles()
        val existing = current.firstOrNull { canonicalEndpointKey(it.endpoint) == targetKey }
        val updatedProfile = if (existing != null) {
            existing.copy(
                endpoint = cleanEndpoint.ifEmpty { existing.endpoint },
                token = if (cleanToken.isNotEmpty()) cleanToken else existing.token,
                preferMobilePreset = preferMobilePreset ?: existing.preferMobilePreset,
                lastConnectedAtMs = nowMs
            )
        } else {
            ConnectionProfile(
                id = UUID.randomUUID().toString(),
                name = defaultName.trim().ifEmpty { cleanEndpoint },
                endpoint = cleanEndpoint,
                token = cleanToken,
                preferMobilePreset = preferMobilePreset ?: false,
                lastConnectedAtMs = nowMs
            )
        }

        if (updatedProfile.endpoint.isNotBlank()) {
            upsert(updatedProfile)
        }
        return updatedProfile
    }

    fun orderedFallbackCandidates(
        primaryEndpoint: String,
        primaryToken: String,
        profiles: List<ConnectionProfile> = listProfiles(),
        discoveredEndpoints: List<String> = emptyList()
    ): List<Pair<String, String>> =
        Companion.orderedFallbackCandidates(
            primaryEndpoint = primaryEndpoint,
            primaryToken = primaryToken,
            profiles = profiles,
            discoveredEndpoints = discoveredEndpoints
        )

    private fun save(profiles: List<ConnectionProfile>) {
        prefs.edit()
            .putString(PREF_KEY_PROFILES, ConnectionProfileCodec.encode(profiles))
            .apply()
    }

    companion object {
        const val PREF_KEY_PROFILES = "connection_profiles_v1"
        private const val DEFAULT_PORT = 8787

        fun sortProfiles(profiles: List<ConnectionProfile>): List<ConnectionProfile> =
            profiles.sortedWith(
                compareByDescending<ConnectionProfile> { it.lastConnectedAtMs }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.id }
            )

        fun upsertInList(
            existing: List<ConnectionProfile>,
            profile: ConnectionProfile
        ): List<ConnectionProfile> {
            val cleanEndpoint = profile.endpoint.trim()
            if (cleanEndpoint.isEmpty()) return sortProfiles(existing)
            val cleanId = profile.id.trim().ifEmpty { UUID.randomUUID().toString() }
            val normalized = profile.copy(
                id = cleanId,
                name = profile.name.trim().ifEmpty { cleanEndpoint },
                endpoint = cleanEndpoint,
                token = profile.token.trim()
            )
            val filtered = existing.filterNot { it.id == cleanId }
            return sortProfiles(filtered + normalized)
        }

        fun deleteFromList(
            existing: List<ConnectionProfile>,
            id: String
        ): List<ConnectionProfile> =
            sortProfiles(existing.filterNot { it.id == id })

        /**
         * Produces deduplicated `(endpoint, token)` candidates in fallback priority order:
         * 1. Current primary endpoint + token
         * 2. Saved profiles sorted by `lastConnectedAtMs` descending
         * 3. Bonjour discovered LAN endpoints
         */
        fun orderedFallbackCandidates(
            primaryEndpoint: String,
            primaryToken: String,
            profiles: List<ConnectionProfile>,
            discoveredEndpoints: List<String>
        ): List<Pair<String, String>> {
            val seenKeys = LinkedHashSet<String>()
            val result = mutableListOf<Pair<String, String>>()

            fun tryAdd(endpoint: String, token: String) {
                val trimmedEndpoint = endpoint.trim()
                if (trimmedEndpoint.isEmpty()) return
                val key = canonicalEndpointKey(trimmedEndpoint)
                if (seenKeys.add(key)) {
                    result.add(trimmedEndpoint to token.trim())
                }
            }

            // 1. Primary target first
            tryAdd(primaryEndpoint, primaryToken)

            // 2. Saved profiles ordered by most recently connected
            for (profile in sortProfiles(profiles)) {
                tryAdd(profile.endpoint, profile.token)
            }

            // 3. Bonjour discovered hosts
            val fallbackToken = primaryToken.trim()
            for (discovered in discoveredEndpoints) {
                tryAdd(discovered, fallbackToken)
            }

            return result
        }

        internal fun canonicalEndpointKey(rawEndpoint: String): String {
            var s = rawEndpoint.trim().lowercase()
            if (s.startsWith("ws://")) {
                s = s.removePrefix("ws://")
            } else if (s.startsWith("wss://")) {
                s = s.removePrefix("wss://")
            }
            s = s.trimEnd('/')
            if (s.isNotEmpty() && !s.contains(":")) {
                s = "$s:$DEFAULT_PORT"
            }
            return s
        }
    }
}
