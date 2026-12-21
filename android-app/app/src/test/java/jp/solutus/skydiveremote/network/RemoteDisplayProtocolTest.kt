package jp.solutus.skydiveremote.network

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteDisplayProtocolTest {

    @Test
    fun parseDisplaysMessage_parsesPhysicalAndVirtualScreens() {
        val payload = JSONObject().apply {
            put("type", "displays")
            put("activeDisplayId", 1L)
            put("revision", 5L)
            put("reason", "initial")
            put(
                "displays",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("id", 1L)
                            put("index", 1)
                            put("name", "Built-in Retina Display")
                            put("width", 3024)
                            put("height", 1964)
                            put("isMain", true)
                            put("isBuiltin", true)
                            put("isVirtual", false)
                            put("kind", "builtin")
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("id", 400L)
                            put("index", 0)
                            put("name", "Agent Screen 4")
                            put("width", 1920)
                            put("height", 1080)
                            put("isMain", false)
                            put("isBuiltin", false)
                            put("isVirtual", true)
                            put("kind", "virtual")
                        }
                    )
                }
            )
        }

        val catalog = RemoteDisplayProtocol.parseDisplaysMessage(payload)
        assertNotNull(catalog)
        assertEquals(1L, catalog!!.activeDisplayId)
        assertEquals(5L, catalog.revision)
        assertEquals("initial", catalog.reason)
        assertEquals(2, catalog.displays.size)

        val builtin = catalog.displays[0]
        assertTrue(builtin.isPhysical)
        assertEquals(RemoteDisplayKind.BUILTIN, builtin.kind)
        assertEquals("[内蔵] Built-in Retina Display", builtin.displayLabel)
        assertEquals("3024×1964", builtin.resolutionLabel)

        val virtual = catalog.displays[1]
        assertFalse(virtual.isPhysical)
        assertEquals(RemoteDisplayKind.VIRTUAL, virtual.kind)
        assertEquals("[仮想] Agent Screen 4", virtual.displayLabel)
    }

    @Test
    fun parseDisplaysMessage_ignoresNonDisplayMessagesAndMalformedEntries() {
        val hello = JSONObject().put("type", "hello").put("host", "MacBook")
        assertNull(RemoteDisplayProtocol.parseDisplaysMessage(hello))

        val partial = JSONObject().apply {
            put("type", "displays")
            put(
                "displays",
                JSONArray().apply {
                    put(JSONObject().put("id", 0L).put("name", "Invalid"))
                    put(JSONObject().put("id", 22L).put("index", 0))
                }
            )
        }
        val catalog = RemoteDisplayProtocol.parseDisplaysMessage(partial)
        assertNotNull(catalog)
        assertEquals(1, catalog!!.displays.size)
        assertEquals(22L, catalog.displays[0].id)
        assertEquals("Display #0", catalog.displays[0].name)
        assertNull(catalog.activeDisplayId)
    }

    @Test
    fun reconcileSelectionOnReconnect_restoresPreferredWhenPresentAndDifferent() {
        val catalog = RemoteDisplayCatalog(
            displays = listOf(
                RemoteDisplayInfo(1L, 0, "Built-in Retina Display", 3024, 1964, true, true, false, RemoteDisplayKind.BUILTIN),
                RemoteDisplayInfo(20L, 1, "Studio Display", 5120, 2880, false, false, false, RemoteDisplayKind.PHYSICAL),
                RemoteDisplayInfo(400L, 2, "Agent Screen 4", 1920, 1080, false, false, true, RemoteDisplayKind.VIRTUAL)
            ),
            activeDisplayId = 1L,
            revision = 1L,
            reason = "initial"
        )

        // Preferred display (20L) exists and differs from host's active (1L) -> re-select 20L
        assertEquals(20L, RemoteDisplayProtocol.reconcileSelectionOnReconnect(catalog, 20L))

        // Already active (1L) -> no redundant select_display
        assertNull(RemoteDisplayProtocol.reconcileSelectionOnReconnect(catalog, 1L))

        // Preferred display disappeared (999L) -> accept host fallback without looping
        assertNull(RemoteDisplayProtocol.reconcileSelectionOnReconnect(catalog, 999L))

        // Unset preference -> accept host default
        assertNull(RemoteDisplayProtocol.reconcileSelectionOnReconnect(catalog, null))
    }

    @Test
    fun buildSelectAndListMessages_includeOptionalToken() {
        val selectWithToken = JSONObject(RemoteDisplayProtocol.buildSelectDisplayMessage(400L, "secret-123"))
        assertEquals("select_display", selectWithToken.getString("type"))
        assertEquals(400L, selectWithToken.getLong("displayId"))
        assertEquals("secret-123", selectWithToken.getString("token"))

        val selectNoToken = JSONObject(RemoteDisplayProtocol.buildSelectDisplayMessage(1L, ""))
        assertEquals("select_display", selectNoToken.getString("type"))
        assertEquals(1L, selectNoToken.getLong("displayId"))
        assertFalse(selectNoToken.has("token"))

        val listMsg = JSONObject(RemoteDisplayProtocol.buildListDisplaysMessage("tok"))
        assertEquals("list_displays", listMsg.getString("type"))
        assertEquals("tok", listMsg.getString("token"))
    }

    @Test
    fun nextDisplayIdToCycle_cyclesThroughDisplaysAndWraps() {
        val d1 = RemoteDisplayInfo(1L, 0, "Built-in Retina Display", 3024, 1964, true, true, false, RemoteDisplayKind.BUILTIN)
        val d2 = RemoteDisplayInfo(400L, 1, "Agent Screen 4", 1920, 1080, false, false, true, RemoteDisplayKind.VIRTUAL)
        val list = listOf(d1, d2)

        assertEquals(400L, RemoteDisplayProtocol.nextDisplayIdToCycle(list, 1L))
        assertEquals(1L, RemoteDisplayProtocol.nextDisplayIdToCycle(list, 400L))
        assertEquals(1L, RemoteDisplayProtocol.nextDisplayIdToCycle(list, null))
        assertNull(RemoteDisplayProtocol.nextDisplayIdToCycle(listOf(d1), 1L))
        assertNull(RemoteDisplayProtocol.nextDisplayIdToCycle(emptyList(), null))
    }
}
