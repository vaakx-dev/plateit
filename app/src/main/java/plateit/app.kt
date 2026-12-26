package plateit

import android.app.Application
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Serializable
import java.time.LocalDate

internal val tabTitles = listOf("Today", "Diary", "Nutrition")

data class Route(
    val title: String, val arg: String = "",
    val key: String = if (title in tabTitles && arg.isEmpty()) "tab:$title" else id(),
    val date: LocalDate = LocalDate.now()
) : Serializable

internal fun startupStack(loaded: Result<Diary?>, saved: List<Route>): List<Route> {
    if (loaded.isFailure) return listOf(Route("Recovery"))
    val started = loaded.getOrNull()?.started == true
    val root = saved.firstOrNull()?.title
    val validRoot = if (started) root in tabTitles else root == "Welcome"
    if (validRoot) return saved
    return listOf(Route(if (started) "Today" else "Welcome"))
}

internal fun List<Route>.push(title: String, arg: String = "", date: LocalDate = last().date): List<Route> {
    val next = Route(title, arg, date = date)
    return this + if (any { it.key == next.key }) next.copy(key = id()) else next
}

internal fun List<Route>.pop() = if (size > 1) dropLast(1) else this

private fun Diary.preferredMeal() = pref("meal").takeIf { it in meals } ?: meals.first()

internal fun Diary.applyEdit(base: Diary, next: Diary): Diary {
    if (this === base) return next
    val changed = next.prefs.filter { (key, value) -> base.prefs[key] != value }
    val merged = prefs - (base.prefs.keys - next.prefs.keys) + changed
    if (base.copy(prefs = next.prefs) == next) return copy(prefs = merged)
    check(base.copy(prefs = prefs) == this)
    return next.copy(prefs = merged)
}

class App(application: Application, private val state: SavedStateHandle) : AndroidViewModel(application) {
    private val store = Store(application)
    private val writes = Mutex()
    private var pending by mutableIntStateOf(0)
    val busy get() = pending > 0
    val messages = SnackbarHostState()
    internal val updates = Updates(application, viewModelScope, ::message)
    var data by mutableStateOf(Diary()); private set
    var catalogue by mutableStateOf<List<Food>>(emptyList()); private set
    var catalogueLoading by mutableStateOf(true); private set
    var stack by mutableStateOf(listOf(Route("Opening"))); private set
    val route get() = stack.last()
    var date: LocalDate
        get() = route.date
        set(value) { navigate(stack.dropLast(1) + route.copy(date = value)) }
    private var selectedMeal by mutableStateOf(state.get<String>("meal").orEmpty())
    var meal: String
        get() = selectedMeal
        set(value) { selectedMeal = value; state["meal"] = value }
    var error by mutableStateOf<String?>(null)
    var rollback by mutableStateOf(false); private set
    var session by mutableIntStateOf(0); private set
    var unlocked by mutableStateOf(false)
    internal val shakeDetector = ShakeDetector()
    internal var reportScreenshot by mutableStateOf<android.graphics.Bitmap?>(null)

    init {
        retry()
        updates.checkIfDue()
        viewModelScope.launch {
            try {
                catalogue = withContext(Dispatchers.IO) { loadCatalogue(application) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "The food catalogue could not be opened. Your own foods are still available." }
            finally { catalogueLoading = false }
        }
    }

    fun retry() {
        stack = listOf(Route("Opening"))
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { store.load(0) } }
            if (loaded.isSuccess) {
                publish(loaded.getOrNull() ?: Diary())
                rollback = withContext(Dispatchers.IO) { store.hasRollback() }
            }
            navigate(startupStack(loaded, state.get<ArrayList<Route>>("routes").orEmpty()))
            openReminder()
        }
    }

    private fun publish(updated: Diary) {
        data = updated
        if (meal !in updated.meals) meal = updated.preferredMeal()
        syncReminders(getApplication(), updated)
    }

    private fun navigate(routes: List<Route>) {
        if (routes.last().title != "Report a problem") reportScreenshot = null
        stack = routes
        state["routes"] = ArrayList(routes)
    }

    fun home(title: String = "Today") = navigate(listOf(Route(title, date = date)))
    fun open(title: String, arg: String = "", date: LocalDate = this.date) = navigate(stack.push(title, arg, date))
    fun back() = navigate(stack.pop())
    fun log(slot: String = meal, date: LocalDate = this.date) { meal = slot; open("Log food", date = date) }

    fun reminder(title: String, arg: String) {
        state["reminder"] = arrayOf(title, arg)
        openReminder()
    }

    private fun openReminder() {
        if (route.title == "Opening") return
        val (title, arg) = state.remove<Array<String>>("reminder") ?: return
        if (!data.started) return
        when {
            title == "Log food" && arg in data.meals -> log(arg, LocalDate.now())
            title == "Track" && arg in tracking -> open("Track", arg, LocalDate.now())
        }
    }

    fun message(text: String) {
        viewModelScope.launch { messages.currentSnackbarData?.dismiss(); messages.showSnackbar(text) }
    }

    fun pref(key: String, value: String) = enqueue("Could not save this setting. Check free storage and retry.") {
        persist(data.copy(prefs = data.prefs + (key to value)), "", replacement = false) { }
    }

    private fun enqueue(failure: String, write: suspend () -> Unit) {
        messages.currentSnackbarData?.dismiss()
        pending++
        val owner = session
        viewModelScope.launch {
            try {
                writes.withLock { if (owner == session) write() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = failure }
            finally { pending-- }
        }
    }

    fun erase() = enqueue("Deletion failed. Please retry.") {
        withContext(Dispatchers.IO) { store.erase() }
        session++
        rollback = false
        unlocked = false
        publish(Diary())
        meal = data.preferredMeal()
        navigate(listOf(Route("Welcome")))
    }

    fun restorePrevious() = enqueue("Cannot restore the recovery copy. Your current diary has not been changed.") {
        val prior = withContext(Dispatchers.IO) { requireNotNull(store.load(1)) }
        persist(prior, "Previous diary restored", replacement = true) { home(if (prior.started) "Today" else "Welcome") }
    }

    fun save(next: Diary, message: String = "", replacement: Boolean = false, done: () -> Unit = {}) {
        val base = data
        val current = route.key
        enqueue("Could not save. Check values and free storage, then retry.") {
            val edited = if (replacement) next else data.applyEdit(base, next)
            persist(edited, message, replacement) { if (current == route.key || replacement) done() }
        }
    }

    private suspend fun persist(next: Diary, message: String, replacement: Boolean, undo: Boolean = false, done: () -> Unit) {
        val old = data
        val changed = withContext(Dispatchers.IO) {
            val updated = if (undo || replacement || next.entries == old.entries || next.complete.isEmpty()) next else {
                val before = old.entries.groupBy { it.date }
                val after = next.entries.groupBy { it.date }
                next.copy(complete = next.complete.filterTo(mutableSetOf()) { before[it] == after[it] })
            }
            store.save(id(), updated, replacement)
            updated
        }
        if (replacement) {
            session++
            rollback = rollback || old.started
            meal = changed.preferredMeal()
            unlocked = false
        }
        publish(changed)
        done()
        if (message.isNotBlank() && pending == 1) viewModelScope.launch {
            val result = messages.showSnackbar(message, "Undo", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) enqueue("Could not undo. Please retry.") {
                if (data === changed) persist(old, "", replacement, undo = true) { if (!old.started) home("Welcome") }
            }
        }
    }

    override fun onCleared() { store.close() }
}
