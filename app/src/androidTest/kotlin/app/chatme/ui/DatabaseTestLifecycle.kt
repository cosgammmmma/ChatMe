package app.chatme.ui

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext

// Room may still be finishing a query when ViewModelStore.clear() requests cancellation.
// Wait for every collector before closing its in-memory connection pool.
internal suspend fun ViewModelStore.clearAndJoin() = withContext(Dispatchers.Main) {
    val jobs = keys().mapNotNull { get(it)?.viewModelScope?.coroutineContext?.job }
    clear()
    jobs.joinAll()
}
