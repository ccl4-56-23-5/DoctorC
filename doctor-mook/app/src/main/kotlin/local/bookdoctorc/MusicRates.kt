package local.bookdoctorc

import android.content.Context
import java.security.MessageDigest

/** Track exceptions survive restarts and follow the source when an old import is moved. */
internal class MusicRates(context: Context) {
    @Volatile private var cached: Pair<String, String>? = null
    private fun slot(key: String): String {
        cached?.let { if (it.first == key) return it.second }
        return digest(key).also { cached = key to it }
    }
    private val preferences = context.getSharedPreferences("music_rates", Context.MODE_PRIVATE)
    val global get() = valid(preferences.getFloat("default", 1f))
    fun overrideOf(key: String) = preferences.getFloat(slot(key), 0f).takeIf { it in .5f..2f }
    fun effective(key: String?) = resolve(global, key?.let(::overrideOf))

    fun choose(key: String, value: Float, single: Boolean) {
        val editor = preferences.edit()
        if (single) editor.putFloat(slot(key), valid(value))
        else editor.putFloat("default", valid(value)).remove(slot(key))
        editor.apply()
    }

    fun follow(key: String) = preferences.edit().remove(slot(key)).apply()

    fun restore(default: Float?, rates: Map<String, Float>) {
        val edit = preferences.edit()
        if (default != null && !preferences.contains("default")) edit.putFloat("default", valid(default))
        for ((key, rate) in rates) if (overrideOf(key) == null) edit.putFloat(slot(key), valid(rate))
        edit.apply()
    }

    fun remap(old: String, new: String) {
        val rate = overrideOf(old) ?: return
        check(preferences.edit().remove(slot(old)).putFloat(slot(new), rate).commit()) { "无法保存单曲倍速" }
    }

    companion object {
        fun valid(rate: Float) = if (rate.isFinite()) rate.coerceIn(.5f, 2f) else 1f
        fun resolve(default: Float, song: Float?) = valid(song ?: default)
        fun title(rate: Float) = rate.toString().removeSuffix(".0") + "×"
        private fun digest(key: String) = "song:" + android.util.Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()), android.util.Base64.NO_WRAP)
    }
}
