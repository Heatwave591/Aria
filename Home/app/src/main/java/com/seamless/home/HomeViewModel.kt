package com.seamless.home

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.seamless.home.data.FoundLight
import com.seamless.home.data.HomeApi
import com.seamless.home.data.HomeState
import com.seamless.home.data.MapLayout
import com.seamless.home.data.Rgb
import com.seamless.home.data.Room
import com.seamless.home.data.VacuumSettings
import com.seamless.home.media.NowPlayingMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class UiState(
    val baseUrl: String,
    val home: HomeState? = null,
    val connected: Boolean = false,
    /** Set when the bridge can't be reached. */
    val error: String? = null,
    /** One-shot message for a snackbar (e.g. a command failed). */
    val notice: String? = null,
)

/** State of the "Rooms & modes" screen. */
data class VacuumUi(
    val open: Boolean = false,
    val rooms: List<Room> = emptyList(),
    val layout: MapLayout? = null,
    val selected: Set<Int> = emptySet(),
    val loading: Boolean = false,
    /** Why the rooms/map couldn't be loaded, if they couldn't. */
    val error: String? = null,
)

/** State of the "Add a light" dialog. */
data class AddLightUi(
    val open: Boolean = false,
    val scanning: Boolean = false,
    val found: List<FoundLight> = emptyList(),
    val error: String? = null,
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("home", Context.MODE_PRIVATE)

    private val _ui = MutableStateFlow(UiState(baseUrl = prefs.getString(KEY_URL, DEFAULT_URL) ?: DEFAULT_URL))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _vacuumUi = MutableStateFlow(VacuumUi())
    val vacuumUi: StateFlow<VacuumUi> = _vacuumUi.asStateFlow()

    private val _addLight = MutableStateFlow(AddLightUi())
    val addLight: StateFlow<AddLightUi> = _addLight.asStateFlow()

    private val _dock = MutableStateFlow(false)

    /** True while the idle "dock" screen (big dimmed clock) is showing. */
    val dock: StateFlow<Boolean> = _dock.asStateFlow()

    private val _idleMinutes = MutableStateFlow(prefs.getInt(KEY_IDLE, DEFAULT_IDLE_MINUTES))

    /** Minutes without a touch before dock mode starts; 0 turns it off. */
    val idleMinutes: StateFlow<Int> = _idleMinutes.asStateFlow()

    private var api = HomeApi(_ui.value.baseUrl)
    private var pollJob: Job? = null
    private var mapJob: Job? = null
    private var idleJob: Job? = null

    /** What's playing in Apple Music (or any media app) on this device. */
    val nowPlaying = NowPlayingMonitor(app)

    /** Call when the screen becomes visible. */
    fun onStart() {
        startPolling()
        if (_vacuumUi.value.open) startMapLoop()
        nowPlaying.start() // also re-checks notification access after returning from Settings
        restartIdleTimer()
    }

    /** Call when the screen is hidden. */
    fun onStop() {
        stopPolling()
        mapJob?.cancel()
        mapJob = null
        nowPlaying.stop()
        idleJob?.cancel()
        _dock.value = false // coming back to the app should show the dashboard
    }

    // --- dock mode -------------------------------------------------------------------------------

    /** Any touch counts as activity and pushes dock mode back. Call for every touch on the screen. */
    fun onUserActivity() {
        if (!_dock.value) restartIdleTimer()
    }

    /** Leave dock mode (touching the dock screen does this). */
    fun wake() {
        _dock.value = false
        restartIdleTimer()
    }

    fun enterDockNow() {
        idleJob?.cancel()
        showDock()
    }

    private fun showDock() {
        // Dialogs float above the dock screen, so close the one that could be open.
        closeVacuumScreen()
        closeAddLight()
        _dock.value = true
    }

    fun setIdleMinutes(minutes: Int) {
        prefs.edit().putInt(KEY_IDLE, minutes).apply()
        _idleMinutes.value = minutes
        restartIdleTimer()
    }

    private fun restartIdleTimer() {
        idleJob?.cancel()
        val minutes = _idleMinutes.value
        if (minutes <= 0) return
        idleJob = viewModelScope.launch {
            delay(minutes * 60_000L)
            showDock()
        }
    }

    override fun onCleared() {
        nowPlaying.stop()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(POLL_MS)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    fun setBaseUrl(url: String) {
        val clean = url.trim().ifBlank { DEFAULT_URL }
        prefs.edit().putString(KEY_URL, clean).apply()
        api = HomeApi(clean)
        _ui.update { it.copy(baseUrl = clean, home = null, connected = false, error = null) }
        viewModelScope.launch { refresh() }
    }

    fun clearNotice() = _ui.update { it.copy(notice = null) }

    fun setLight(id: String, on: Boolean? = null, brightness: Int? = null, color: Rgb? = null) {
        // Update the screen immediately; the next refresh confirms or corrects it.
        _ui.update { s ->
            s.copy(home = s.home?.let { h ->
                h.copy(lights = h.lights.map {
                    if (it.id != id) it
                    else it.copy(on = on ?: it.on, brightness = brightness ?: it.brightness, color = color ?: it.color)
                })
            })
        }
        act { api.setLight(id, on, brightness, color) }
    }

    // --- groups ----------------------------------------------------------------------------------

    /** Switch a whole group, or set its brightness. Shows the change at once; the next refresh confirms it. */
    fun setGroup(group: String, on: Boolean? = null, brightness: Int? = null) {
        _ui.update { s ->
            s.copy(home = s.home?.let { h ->
                h.copy(lights = h.lights.map {
                    if (it.group != group) it
                    else it.copy(on = on ?: it.on, brightness = brightness ?: it.brightness)
                })
            })
        }
        act { api.setGroup(group, on, brightness) }
    }

    /** Switch every light, or set all their brightness. */
    fun setAllLights(on: Boolean? = null, brightness: Int? = null) {
        _ui.update { s ->
            s.copy(home = s.home?.let { h ->
                h.copy(lights = h.lights.map { it.copy(on = on ?: it.on, brightness = brightness ?: it.brightness) })
            })
        }
        act { api.setAllLights(on, brightness) }
    }

    fun setLightGroup(id: String, group: String) {
        val clean = group.trim()
        _ui.update { s ->
            s.copy(home = s.home?.let { h ->
                h.copy(lights = h.lights.map { if (it.id == id) it.copy(group = clean) else it })
            })
        }
        act { api.setLightGroup(id, clean) }
    }

    // --- adding a light --------------------------------------------------------------------------

    fun openAddLight() {
        _addLight.value = AddLightUi(open = true)
        scanLights()
    }

    fun closeAddLight() {
        _addLight.value = AddLightUi()
    }

    fun scanLights() {
        _addLight.update { it.copy(scanning = true, error = null) }
        viewModelScope.launch {
            try {
                val found = api.discoverLights()
                _addLight.update { it.copy(scanning = false, found = found) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _addLight.update { it.copy(scanning = false, error = e.message ?: "Couldn't search for lights") }
            }
        }
    }

    /** Flash the bulb; a failure here isn't worth telling anyone about. */
    fun identifyLight(light: FoundLight) {
        viewModelScope.launch {
            try {
                api.identifyLight(light)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun addLight(name: String, light: FoundLight, group: String) {
        viewModelScope.launch {
            try {
                api.addLight(name.trim(), light, group.trim())
                closeAddLight()
                _ui.update { it.copy(notice = "Added ${name.trim()}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _addLight.update { it.copy(error = e.message ?: "Couldn't add the light") }
            }
            refresh()
        }
    }

    fun vacuum(action: String) = act { api.vacuum(action) }

    fun runScene(id: String) = act { api.runScene(id) }

    // --- vacuum: rooms, modes, presets -----------------------------------------------------------

    fun openVacuumScreen() {
        _vacuumUi.update { it.copy(open = true, loading = it.rooms.isEmpty(), error = null) }
        startMapLoop()
    }

    fun closeVacuumScreen() {
        mapJob?.cancel()
        mapJob = null
        _vacuumUi.update { it.copy(open = false) }
    }

    /** Loads rooms + map, then refreshes the map every so often so you can watch a clean in progress. */
    private fun startMapLoop() {
        if (mapJob?.isActive == true) return
        mapJob = viewModelScope.launch {
            while (isActive) {
                try {
                    val layout = api.layout()
                    val rooms = layout.rooms.map { Room(it.id, it.name) }
                    _vacuumUi.update {
                        it.copy(
                            rooms = rooms,
                            layout = layout,
                            selected = it.selected.filter { id -> rooms.any { r -> r.id == id } }.toSet(),
                            loading = false,
                            error = null,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _vacuumUi.update { it.copy(loading = false, error = e.message ?: "Couldn't load the map") }
                }
                delay(MAP_POLL_MS)
            }
        }
    }

    fun toggleRoom(id: Int) = _vacuumUi.update {
        it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id)
    }

    fun selectAllRooms() = _vacuumUi.update { it.copy(selected = it.rooms.map { r -> r.id }.toSet()) }

    fun clearRooms() = _vacuumUi.update { it.copy(selected = emptySet()) }

    /** Suction / water / mode apply to the vacuum right away, like in the Roborock app. */
    fun setVacuumSettings(change: VacuumSettings) {
        _ui.update { s ->
            s.copy(home = s.home?.let { h ->
                val cur = h.vacuum.settings
                h.copy(vacuum = h.vacuum.copy(settings = VacuumSettings(
                    suction = change.suction ?: cur.suction,
                    water = change.water ?: cur.water,
                    mode = change.mode ?: cur.mode,
                )))
            })
        }
        act { api.setSettings(change) }
    }

    fun cleanSelected() {
        val rooms = _vacuumUi.value.selected.toList()
        if (rooms.isEmpty()) return
        act { api.cleanRooms(rooms) }
    }

    fun savePreset(name: String) {
        val rooms = _vacuumUi.value.selected.toList()
        val settings = _ui.value.home?.vacuum?.settings ?: VacuumSettings()
        if (rooms.isEmpty() || name.isBlank()) return
        act { api.createPreset(name.trim(), rooms, settings) }
    }

    fun deletePreset(id: String) = act { api.deletePreset(id) }

    fun runPreset(id: String) = act { api.runPreset(id) }

    private fun act(call: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(notice = e.message ?: "Command failed") }
            }
            refresh()
        }
    }

    private suspend fun refresh() {
        try {
            val state = api.state()
            _ui.update { it.copy(home = state, connected = true, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(connected = false, error = e.message ?: "Can't reach the home bridge") }
        }
    }

    companion object {
        // With `adb reverse tcp:8000 tcp:8000` this reaches the PC's bridge over USB.
        const val DEFAULT_URL = "http://localhost:8000"
        private const val KEY_URL = "baseUrl"
        private const val KEY_IDLE = "idleMinutes"
        const val DEFAULT_IDLE_MINUTES = 5
        private const val POLL_MS = 3_000L
        private const val MAP_POLL_MS = 15_000L
    }
}
