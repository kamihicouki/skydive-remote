package jp.solutus.skydiveremote.network

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionProfileStoreTest {

    /**
     * Minimal JVM-only in-memory [SharedPreferences] double so [ConnectionProfileStore]
     * can be thoroughly tested under plain JUnit4 without Robolectric.
     */
    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int) = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long) = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float) = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean) = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?) = apply {
                if (key != null) removals.add(key)
            }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    @Test
    fun codecRoundTripsJapaneseNamesTokensAndSpecialCharacters() {
        val original = listOf(
            ConnectionProfile(
                id = "home-mac",
                name = "自宅 MacBook Pro「書斎」",
                endpoint = "192.168.1.24:8787",
                token = "tok_\"quote\"\\slash\nline\t日本語!",
                preferMobilePreset = false,
                lastConnectedAtMs = 1_765_000_123_456L
            ),
            ConnectionProfile(
                id = "tailscale-mac",
                name = "外出先 Tailscale / 車載用",
                endpoint = "100.88.12.34:8787",
                token = "",
                preferMobilePreset = true,
                lastConnectedAtMs = 1_765_000_000_000L
            )
        )

        val encoded = ConnectionProfileCodec.encode(original)
        val decoded = ConnectionProfileCodec.decode(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun codecHandlesEmptyBlankAndMalformedJsonGracefully() {
        assertTrue(ConnectionProfileCodec.decode(null).isEmpty())
        assertTrue(ConnectionProfileCodec.decode("").isEmpty())
        assertTrue(ConnectionProfileCodec.decode("   ").isEmpty())
        assertTrue(ConnectionProfileCodec.decode("{not-an-array}").isEmpty())
        assertTrue(ConnectionProfileCodec.decode("[{\"broken\":").isEmpty())
    }

    @Test
    fun storeUpsertsSortsByRecencyAndDeletesCleanly() {
        val store = ConnectionProfileStore(InMemorySharedPreferences())

        store.upsert(
            ConnectionProfile(
                id = "p1",
                name = "オフィス Mac",
                endpoint = "10.0.0.15:8787",
                token = "office-tok",
                lastConnectedAtMs = 1_000L
            )
        )
        store.upsert(
            ConnectionProfile(
                id = "p2",
                name = "自宅 Mac",
                endpoint = "192.168.1.10:8787",
                token = "home-tok",
                lastConnectedAtMs = 5_000L
            )
        )
        store.upsert(
            ConnectionProfile(
                id = "p3",
                name = "Tailscale Mac",
                endpoint = "100.64.0.9:8787",
                preferMobilePreset = true,
                lastConnectedAtMs = 3_000L
            )
        )

        val sorted = store.listProfiles()
        assertEquals(listOf("p2", "p3", "p1"), sorted.map { it.id })

        // Updating p1 with newer timestamp promotes it to the top
        store.upsert(
            sorted.last().copy(name = "オフィス MacBook (更新)", lastConnectedAtMs = 9_000L)
        )
        val afterUpdate = store.listProfiles()
        assertEquals(listOf("p1", "p2", "p3"), afterUpdate.map { it.id })
        assertEquals("オフィス MacBook (更新)", afterUpdate.first().name)

        // Delete removes exact profile
        store.delete("p2")
        assertEquals(listOf("p1", "p3"), store.listProfiles().map { it.id })
        assertNull(store.getProfile("p2"))
        assertNotNull(store.getProfile("p1"))
    }

    @Test
    fun recordSuccessfulConnectionUpdatesExistingOrCreatesProfile() {
        val store = ConnectionProfileStore(InMemorySharedPreferences())
        store.upsert(
            ConnectionProfile(
                id = "home",
                name = "自宅 Mac",
                endpoint = "192.168.1.10:8787",
                token = "saved-secret",
                lastConnectedAtMs = 1_000L
            )
        )

        val updated = store.recordSuccessfulConnection(
            endpoint = "ws://192.168.1.10:8787",
            token = "",
            nowMs = 8_000L
        )
        assertEquals("home", updated.id)
        assertEquals("saved-secret", updated.token)
        assertEquals(8_000L, updated.lastConnectedAtMs)
        assertEquals(1, store.listProfiles().size)

        val created = store.recordSuccessfulConnection(
            endpoint = "100.90.1.2:8787",
            token = "ts-token",
            defaultName = "Tailscale",
            preferMobilePreset = true,
            nowMs = 9_000L
        )
        assertEquals("Tailscale", created.name)
        assertTrue(created.preferMobilePreset)
        assertEquals(2, store.listProfiles().size)
        assertEquals(created.id, store.listProfiles().first().id)
    }

    @Test
    fun orderedFallbackCandidatesFollowsPriorityAndDeduplicates() {
        val profiles = listOf(
            ConnectionProfile(
                id = "older",
                name = "旧LAN",
                endpoint = "192.168.1.50:8787",
                token = "old-tok",
                lastConnectedAtMs = 1_000L
            ),
            ConnectionProfile(
                id = "recent",
                name = "Tailscale",
                endpoint = "100.88.1.2:8787",
                token = "ts-tok",
                lastConnectedAtMs = 5_000L
            ),
            ConnectionProfile(
                id = "dup-primary",
                name = "自宅",
                endpoint = "ws://192.168.1.10:8787/",
                token = "profile-tok",
                lastConnectedAtMs = 9_000L
            )
        )

        val candidates = ConnectionProfileStore.orderedFallbackCandidates(
            primaryEndpoint = " 192.168.1.10:8787 ",
            primaryToken = "primary-tok",
            profiles = profiles,
            discoveredEndpoints = listOf(
                "192.168.1.10", // Same host with implicit default port 8787 -> deduplicated
                "192.168.1.50:8787", // Already in saved profiles -> deduplicated
                "192.168.1.99:8787", // Brand new Bonjour host
                "  " // Ignored blank
            )
        )

        assertEquals(
            listOf(
                "192.168.1.10:8787" to "primary-tok",
                "100.88.1.2:8787" to "ts-tok",
                "192.168.1.50:8787" to "old-tok",
                "192.168.1.99:8787" to "primary-tok"
            ),
            candidates
        )
    }
}
