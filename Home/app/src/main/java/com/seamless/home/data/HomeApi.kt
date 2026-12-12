package com.seamless.home.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Rgb(val r: Int, val g: Int, val b: Int)

data class LightState(
    val id: String,
    val name: String,
    val online: Boolean,
    val on: Boolean,
    val brightness: Int,
    val color: Rgb,
    /** The group it belongs to ("Living room", "Bar"), or empty for none. */
    val group: String = "",
    /** White colour temperature, or 0 when the light is showing an RGB colour. */
    val kelvin: Int = 0,
)

/** One step of a scene. Exactly one of [light] (a light id, or "all"), [vacuum] or [preset] is set. */
data class SceneStep(
    val light: String? = null,
    val on: Boolean? = null,
    val brightness: Int? = null,
    val color: Rgb? = null,
    val kelvin: Int? = null,
    val vacuum: String? = null,
    val preset: String? = null,
)

/** A scene with everything it does (the dashboard's [Scene] only has the name and icon). */
data class SceneFull(val id: String, val name: String, val icon: String, val steps: List<SceneStep>)

/**
 * Runs [scene] at [time] (24 h, "07:30") on [days] (Monday = 0 ... Sunday = 6). With an [end] time
 * the bridge turns off what the scene turned on then; an end before the start means the next day.
 */
data class Routine(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val time: String,
    val days: List<Int>,
    val scene: String,
    val end: String? = null,
)

/** How the bridge addresses a group: the name in lower case with dashes. */
fun groupId(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** API strings: suction quiet|balanced|turbo|max|max_plus, water low|medium|high, mode vacuum|vac_and_mop|mop. */
data class VacuumSettings(val suction: String? = null, val water: String? = null, val mode: String? = null)

data class VacuumState(
    val name: String,
    val online: Boolean,
    val status: String,
    val battery: Int,
    val error: String?,
    val settings: VacuumSettings = VacuumSettings(),
    val charging: Boolean = false,
)

/** A light the bridge can see on the network but that isn't on the dashboard yet. */
data class FoundLight(val device: String, val ip: String, val model: String)

data class Room(val id: Int, val name: String)

/** One room as an aligned rectangle, in map-grid cells (y points down). x1/y1 are exclusive. */
data class RoomTile(val id: Int, val name: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float)

data class MapPoint(val x: Float, val y: Float)

/** What the Rooms & modes screen draws: room tiles, plus the robot and its dock. */
data class MapLayout(
    val rooms: List<RoomTile>,
    val robot: MapPoint?,
    val dock: MapPoint?,
)

data class Preset(val id: String, val name: String, val rooms: List<Int>, val settings: VacuumSettings)

data class Scene(val id: String, val name: String, val icon: String)

data class HomeState(
    val lights: List<LightState>,
    val vacuum: VacuumState,
    val scenes: List<Scene>,
    val presets: List<Preset>,
)

class ApiException(message: String) : Exception(message)

/** Talks to the Python bridge (see /app in the repo root). Plain HTTP + JSON. */
class HomeApi(baseUrl: String) {
    private val base = baseUrl.trim().trimEnd('/')

    suspend fun state(): HomeState = parseState(text("GET", "/api/state"))

    suspend fun setLight(id: String, on: Boolean? = null, brightness: Int? = null, color: Rgb? = null) {
        val body = JSONObject().apply {
            on?.let { put("on", it) }
            brightness?.let { put("brightness", it) }
            color?.let { put("color", JSONObject().put("r", it.r).put("g", it.g).put("b", it.b)) }
        }
        text("POST", "/api/lights/$id", body.toString())
    }

    /** Govee lights on the network that aren't on the dashboard yet. */
    suspend fun discoverLights(): List<FoundLight> =
        JSONArray(text("GET", "/api/lights/discover")).mapObjects {
            FoundLight(it.getString("device"), it.getString("ip"), it.optString("model", "?"))
        }

    /** Flashes the bulb so you can see which one it is. */
    suspend fun identifyLight(light: FoundLight) {
        text("POST", "/api/lights/identify", JSONObject().put("ip", light.ip).toString())
    }

    suspend fun addLight(name: String, light: FoundLight, group: String) {
        val body = JSONObject().put("name", name).put("device", light.device).put("ip", light.ip).put("group", group)
        text("POST", "/api/lights", body.toString())
    }

    /** Moves a light to a group; an empty name takes it out of its group. */
    suspend fun setLightGroup(id: String, group: String) {
        text("POST", "/api/lights/$id/group", JSONObject().put("group", group).toString())
    }

    /** Sets every light at once. */
    suspend fun setAllLights(on: Boolean? = null, brightness: Int? = null) {
        val body = JSONObject().apply {
            on?.let { put("on", it) }
            brightness?.let { put("brightness", it) }
        }
        text("POST", "/api/lights-all", body.toString())
    }

    /** Sets every light in a group at once. */
    suspend fun setGroup(group: String, on: Boolean? = null, brightness: Int? = null) {
        val body = JSONObject().apply {
            on?.let { put("on", it) }
            brightness?.let { put("brightness", it) }
        }
        text("POST", "/api/groups/${groupId(group)}", body.toString())
    }

    suspend fun vacuum(action: String) {
        text("POST", "/api/vacuum/$action")
    }

    suspend fun runScene(id: String) {
        text("POST", "/api/scenes/$id")
    }

    // --- scenes you can create and edit ---

    suspend fun scenes(): List<SceneFull> = JSONArray(text("GET", "/api/scenes")).mapObjects { s ->
        SceneFull(
            id = s.getString("id"),
            name = s.getString("name"),
            icon = s.optString("icon", ""),
            steps = s.getJSONArray("actions").mapObjects { parseStep(it) },
        )
    }

    /** The lights exactly as they are now, as scene steps. */
    suspend fun captureScene(): List<SceneStep> =
        JSONArray(text("GET", "/api/scenes/capture")).mapObjects { parseStep(it) }

    /** Creates the scene when [id] is null, otherwise replaces that scene. */
    suspend fun saveScene(id: String?, name: String, icon: String, steps: List<SceneStep>) {
        val body = JSONObject().put("name", name).put("icon", icon)
            .put("actions", JSONArray(steps.map { stepJson(it) }))
        if (id == null) text("POST", "/api/scenes", body.toString()) else text("PUT", "/api/scenes/$id", body.toString())
    }

    suspend fun deleteScene(id: String) {
        text("DELETE", "/api/scenes/$id")
    }

    // --- routines ---

    suspend fun routines(): List<Routine> = JSONArray(text("GET", "/api/routines")).mapObjects { r ->
        Routine(
            id = r.getString("id"),
            name = r.getString("name"),
            enabled = r.optBoolean("enabled", true),
            time = r.getString("time"),
            days = r.getJSONArray("days").let { a -> (0 until a.length()).map { a.getInt(it) } },
            scene = r.getString("scene"),
            end = if (r.isNull("end")) null else r.optString("end").ifBlank { null },
        )
    }

    /** Creates the routine when [id] is null, otherwise replaces that routine. */
    suspend fun saveRoutine(
        id: String?,
        name: String,
        time: String,
        days: List<Int>,
        scene: String,
        enabled: Boolean,
        end: String?,
    ) {
        val body = JSONObject().put("name", name).put("time", time).put("days", JSONArray(days))
            .put("scene", scene).put("enabled", enabled)
        if (end != null) body.put("end", end)
        if (id == null) text("POST", "/api/routines", body.toString()) else text("PUT", "/api/routines/$id", body.toString())
    }

    suspend fun deleteRoutine(id: String) {
        text("DELETE", "/api/routines/$id")
    }

    private fun parseStep(o: JSONObject): SceneStep {
        fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
        fun int(k: String) = if (o.has(k) && !o.isNull(k)) o.getInt(k) else null
        return SceneStep(
            light = str("light"),
            on = if (o.has("on") && !o.isNull("on")) o.getBoolean("on") else null,
            brightness = int("brightness"),
            color = o.optJSONObject("color")?.let { Rgb(it.getInt("r"), it.getInt("g"), it.getInt("b")) },
            kelvin = int("kelvin"),
            vacuum = str("vacuum"),
            preset = str("preset"),
        )
    }

    private fun stepJson(s: SceneStep) = JSONObject().apply {
        s.light?.let { put("light", it) }
        s.on?.let { put("on", it) }
        s.brightness?.let { put("brightness", it) }
        s.color?.let { put("color", JSONObject().put("r", it.r).put("g", it.g).put("b", it.b)) }
        s.kelvin?.let { put("kelvin", it) }
        s.vacuum?.let { put("vacuum", it) }
        s.preset?.let { put("preset", it) }
    }

    // --- vacuum rooms, modes, map, presets ---

    /** Tidy room tiles + robot/dock/no-go zones for drawing the map. */
    suspend fun layout(): MapLayout {
        val o = JSONObject(text("GET", "/api/vacuum/layout"))
        fun point(p: JSONObject?) = p?.let { MapPoint(it.getDouble("x").toFloat(), it.getDouble("y").toFloat()) }
        return MapLayout(
            rooms = o.getJSONArray("rooms").mapObjects { r ->
                RoomTile(
                    r.getInt("id"), r.getString("name"),
                    r.getDouble("x0").toFloat(), r.getDouble("y0").toFloat(),
                    r.getDouble("x1").toFloat(), r.getDouble("y1").toFloat(),
                )
            },
            robot = point(o.optJSONObject("robot")),
            dock = point(o.optJSONObject("dock")),
        )
    }

    suspend fun setSettings(s: VacuumSettings) {
        text("POST", "/api/vacuum/settings", settingsJson(s).toString())
    }

    suspend fun cleanRooms(rooms: List<Int>) {
        text("POST", "/api/vacuum/clean", JSONObject().put("rooms", JSONArray(rooms)).toString())
    }

    suspend fun createPreset(name: String, rooms: List<Int>, s: VacuumSettings) {
        val body = settingsJson(s).put("name", name).put("rooms", JSONArray(rooms))
        text("POST", "/api/presets", body.toString())
    }

    suspend fun deletePreset(id: String) {
        text("DELETE", "/api/presets/$id")
    }

    suspend fun runPreset(id: String) {
        text("POST", "/api/presets/$id/run")
    }

    private fun settingsJson(s: VacuumSettings) = JSONObject().apply {
        s.suction?.let { put("suction", it) }
        s.water?.let { put("water", it) }
        s.mode?.let { put("mode", it) }
    }

    // --- plumbing ---

    private suspend fun text(method: String, path: String, body: String? = null): String =
        bytes(method, path, body).toString(Charsets.UTF_8)

    private suspend fun bytes(method: String, path: String, body: String? = null): ByteArray =
        withContext(Dispatchers.IO) {
            val conn = URL(base + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 3_000
                conn.readTimeout = 45_000 // the Roborock goes via the cloud; the map in particular can be slow
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val data = stream?.use { it.readBytes() } ?: ByteArray(0)
                if (code !in 200..299) {
                    throw ApiException(errorDetail(data.toString(Charsets.UTF_8)) ?: "Bridge returned HTTP $code")
                }
                data
            } finally {
                conn.disconnect()
            }
        }

    /** The bridge's error body is {"detail": "message"} (or a list for validation errors). */
    private fun errorDetail(text: String): String? = runCatching {
        val o = JSONObject(text)
        val d = o.opt("detail")
        if (d is JSONArray) d.optJSONObject(0)?.optString("msg") else (d as? String)?.ifBlank { null }
    }.getOrNull()

    private fun parseSettings(o: JSONObject?) = VacuumSettings(
        suction = o?.optString("suction")?.ifBlank { null },
        water = o?.optString("water")?.ifBlank { null },
        mode = o?.optString("mode")?.ifBlank { null },
    )

    private fun parseState(text: String): HomeState {
        val o = JSONObject(text)
        val lights = o.getJSONArray("lights").mapObjects { l ->
            val c = l.getJSONObject("color")
            LightState(
                id = l.getString("id"),
                name = l.getString("name"),
                online = l.optBoolean("online", true),
                on = l.getBoolean("on"),
                brightness = l.getInt("brightness"),
                color = Rgb(c.getInt("r"), c.getInt("g"), c.getInt("b")),
                group = l.optString("group", ""),
                kelvin = l.optInt("kelvin", 0),
            )
        }
        val v = o.getJSONObject("vacuum")
        val vacuum = VacuumState(
            name = v.optString("name", "Vacuum"),
            online = v.optBoolean("online", false),
            status = v.optString("status", "unavailable"),
            battery = v.optInt("battery", 0),
            error = if (v.isNull("error")) null else v.optString("error").ifBlank { null },
            settings = parseSettings(v.optJSONObject("settings")),
            charging = v.optBoolean("charging", false),
        )
        val scenes = o.getJSONArray("scenes").mapObjects { s ->
            Scene(s.getString("id"), s.getString("name"), s.optString("icon", ""))
        }
        val presets = (o.optJSONArray("presets") ?: JSONArray()).mapObjects { p ->
            Preset(
                id = p.getString("id"),
                name = p.getString("name"),
                rooms = p.getJSONArray("rooms").let { a -> (0 until a.length()).map { a.getInt(it) } },
                settings = parseSettings(p),
            )
        }
        return HomeState(lights, vacuum, scenes, presets)
    }

    private fun <T> JSONArray.mapObjects(f: (JSONObject) -> T): List<T> =
        (0 until length()).map { f(getJSONObject(it)) }
}
