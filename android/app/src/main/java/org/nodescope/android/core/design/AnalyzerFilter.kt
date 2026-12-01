package org.nodescope.android.core.design

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import org.nodescope.android.core.network.normalizeHost

/** Keep each analyzer's filters when switching sources or restarting the app. */
@Composable
fun <T> rememberAnalyzerFilter(
    host: String?, name: String, default: T, read: (String) -> T, write: (T) -> String?,
): MutableState<T> {
    val context = LocalContext.current
    val key = host?.let { runCatching { normalizeHost(it) }.getOrNull() }?.let { "$it:$name" }
    return remember(context, key, name) {
        val storage = context.getSharedPreferences("analyzer_filters", Context.MODE_PRIVATE)
        val state = mutableStateOf(key?.let { storage.getString(it, null) }?.let(read) ?: default)
        object : MutableState<T> {
            override var value: T
                get() = state.value
                set(value) {
                    state.value = value
                    if (key != null) storage.edit().putString(key, write(value)).apply()
                }
            override fun component1(): T = value
            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

@Composable
inline fun <reified T : Enum<T>> rememberAnalyzerEnumFilter(host: String, name: String, default: T): MutableState<T> =
    rememberAnalyzerFilter(host, name, default, { token -> enumValues<T>().firstOrNull { it.name == token } ?: default }, { it.name })
