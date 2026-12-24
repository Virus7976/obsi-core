package app.obsi.core.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

/**
 * The names you gave the voices in each item, kept on the phone: item id to its names, keyed the way
 * [TranscriptTurns] reads them ("v0", "v1", "n:john", "w123"). One small file for the whole app.
 */
class SpeakerNames private constructor(context: Context) :
    JsonFileStore<Map<String, Map<String, String>>>(File(context.filesDir, "speakers.json")) {

    private val _state = MutableStateFlow(readOrNull().orEmpty())
    val state: StateFlow<Map<String, Map<String, String>>> = _state.asStateFlow()

    override fun encode(value: Map<String, Map<String, String>>) = storeJson.encodeToString(SER, value)
    override fun decode(text: String) = storeJson.decodeFromString(SER, text)

    /** The names given in item [itemId]. */
    fun of(itemId: String): Map<String, String> = _state.value[itemId].orEmpty()

    /** Keeps [names] for item [itemId]. An empty map forgets the item. */
    fun set(itemId: String, names: Map<String, String>) {
        _state.update { if (names.isEmpty()) it - itemId else it + (itemId to names) }
        persist(_state.value)
    }

    /** Every name given in this app, most used first, for the picker. */
    fun given(): List<String> = _state.value.values.flatMap { it.values }.filter { it.isNotBlank() }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    companion object {
        private val SER = MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer()))

        @Volatile private var one: SpeakerNames? = null

        /** The one store for this app. */
        fun get(context: Context): SpeakerNames =
            one ?: synchronized(this) { one ?: SpeakerNames(context.applicationContext).also { one = it } }
    }
}
