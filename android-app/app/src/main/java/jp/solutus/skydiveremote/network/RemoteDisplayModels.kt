package jp.solutus.skydiveremote.network

import org.json.JSONObject

enum class RemoteDisplayKind(val wireValue: String, val badgeLabel: String) {
    BUILTIN("builtin", "内蔵"),
    PHYSICAL("physical", "物理"),
    VIRTUAL("virtual", "仮想"),
    UNKNOWN("unknown", "");

    companion object {
        fun fromWire(value: String?, isBuiltin: Boolean, isVirtual: Boolean): RemoteDisplayKind {
            return when (value?.trim()?.lowercase()) {
                "builtin" -> BUILTIN
                "physical" -> PHYSICAL
                "virtual" -> VIRTUAL
                "unknown" -> UNKNOWN
                else -> when {
                    isBuiltin -> BUILTIN
                    isVirtual -> VIRTUAL
                    else -> PHYSICAL
                }
            }
        }
    }
}

data class RemoteDisplayInfo(
    val id: Long,
    val index: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val isMain: Boolean,
    val isBuiltin: Boolean,
    val isVirtual: Boolean,
    val kind: RemoteDisplayKind
) {
    val isPhysical: Boolean
        get() = !isVirtual

    val resolutionLabel: String
        get() = if (width > 0 && height > 0) "${width}×${height}" else ""

    val displayLabel: String
        get() {
            val tag = kind.badgeLabel
            return if (tag.isNotEmpty()) "[$tag] $name" else name
        }
}

data class RemoteDisplayCatalog(
    val displays: List<RemoteDisplayInfo>,
    val activeDisplayId: Long?,
    val revision: Long,
    val reason: String
)

object RemoteDisplayProtocol {
    const val CAPABILITY_DISPLAY_SELECT_V1 = "display_select_v1"

    fun parseDisplaysMessage(json: JSONObject): RemoteDisplayCatalog? {
        if (json.optString("type") != "displays") return null
        val arr = json.optJSONArray("displays") ?: return RemoteDisplayCatalog(
            displays = emptyList(),
            activeDisplayId = if (json.has("activeDisplayId")) json.optLong("activeDisplayId", -1L).takeIf { it > 0L } else null,
            revision = json.optLong("revision", 0L),
            reason = json.optString("reason", "")
        )

        val parsed = ArrayList<RemoteDisplayInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optLong("id", -1L)
            if (id <= 0L) continue
            val index = item.optInt("index", i)
            val isBuiltin = item.optBoolean("isBuiltin", false)
            val isVirtual = item.optBoolean("isVirtual", false)
            val kind = RemoteDisplayKind.fromWire(
                value = item.optString("kind", ""),
                isBuiltin = isBuiltin,
                isVirtual = isVirtual
            )
            val rawName = item.optString("name", "").trim()
            val name = rawName.ifEmpty { if (isBuiltin) "Built-in Display" else "Display #$index" }
            parsed.add(
                RemoteDisplayInfo(
                    id = id,
                    index = index,
                    name = name,
                    width = item.optInt("width", 0).coerceAtLeast(0),
                    height = item.optInt("height", 0).coerceAtLeast(0),
                    isMain = item.optBoolean("isMain", false),
                    isBuiltin = isBuiltin,
                    isVirtual = isVirtual,
                    kind = kind
                )
            )
        }

        val activeId = if (json.has("activeDisplayId") && !json.isNull("activeDisplayId")) {
            json.optLong("activeDisplayId", -1L).takeIf { it > 0L }
        } else {
            null
        }

        return RemoteDisplayCatalog(
            displays = parsed,
            activeDisplayId = activeId,
            revision = json.optLong("revision", 0L),
            reason = json.optString("reason", "")
        )
    }

    fun buildSelectDisplayMessage(displayId: Long, token: String = ""): String {
        return JSONObject().apply {
            put("type", "select_display")
            put("displayId", displayId)
            if (token.isNotBlank()) put("token", token.trim())
        }.toString()
    }

    fun buildListDisplaysMessage(token: String = ""): String {
        return JSONObject().apply {
            put("type", "list_displays")
            if (token.isNotBlank()) put("token", token.trim())
        }.toString()
    }

    /**
     * Determines whether the client should re-select [preferredDisplayId] upon reconnect.
     * - Returns [preferredDisplayId] if it still exists in [catalog] and differs from [catalog.activeDisplayId].
     * - Returns `null` if it is already active, unset, or no longer present in [catalog] (topology fallback).
     */
    fun reconcileSelectionOnReconnect(
        catalog: RemoteDisplayCatalog,
        preferredDisplayId: Long?
    ): Long? {
        if (preferredDisplayId == null || preferredDisplayId <= 0L) return null
        val exists = catalog.displays.any { it.id == preferredDisplayId }
        if (!exists) return null
        if (catalog.activeDisplayId == preferredDisplayId) return null
        return preferredDisplayId
    }

    /**
     * Picks the next display ID when the user taps the 1-tap quick display cycle button.
     */
    fun nextDisplayIdToCycle(
        displays: List<RemoteDisplayInfo>,
        activeDisplayId: Long?
    ): Long? {
        if (displays.size < 2) return null
        val currentIdx = displays.indexOfFirst { it.id == activeDisplayId }
        val nextIdx = if (currentIdx < 0) 0 else (currentIdx + 1) % displays.size
        val candidate = displays[nextIdx].id
        return if (candidate == activeDisplayId) null else candidate
    }
}
