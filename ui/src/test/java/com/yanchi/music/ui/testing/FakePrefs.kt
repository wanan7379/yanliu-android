package com.yanchi.music.ui.testing

import android.content.SharedPreferences

/**
 * 纯 JVM 用例用的内存版 SharedPreferences。
 *
 * 只实现「读写一个值」这条平时真的会被用到的路径；`getAll()` 之类照实拼出来，
 * 监听器注册忽略（这些用例不关心回调）。放一份在这里，视频域与搜索域的用例共用。
 */
class FakePrefs : SharedPreferences {
    val strings = mutableMapOf<String, String>()
    val longs = mutableMapOf<String, Long>()
    val ints = mutableMapOf<String, Int>()
    val booleans = mutableMapOf<String, Boolean>()
    val floats = mutableMapOf<String, Float>()
    val stringSets = mutableMapOf<String, Set<String>>()

    override fun getString(key: String, defValue: String?): String? = strings[key] ?: defValue
    override fun getLong(key: String, defValue: Long): Long = longs[key] ?: defValue
    override fun getInt(key: String, defValue: Int): Int = ints[key] ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = booleans[key] ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = floats[key] ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        stringSets[key]?.toMutableSet() ?: defValues

    override fun getAll(): MutableMap<String, *> = HashMap<String, Any>().apply {
        putAll(strings)
        putAll(longs)
        putAll(ints)
        putAll(booleans)
        putAll(floats)
        putAll(stringSets)
    }

    override fun contains(key: String): Boolean =
        strings.containsKey(key) || longs.containsKey(key) || ints.containsKey(key) ||
            booleans.containsKey(key) || floats.containsKey(key) || stringSets.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Editor()

    private inner class Editor : SharedPreferences.Editor {
        private val pendingString = mutableMapOf<String, String>()
        private val pendingLong = mutableMapOf<String, Long>()
        private val pendingInt = mutableMapOf<String, Int>()
        private val pendingBoolean = mutableMapOf<String, Boolean>()
        private val pendingFloat = mutableMapOf<String, Float>()
        private val pendingSet = mutableMapOf<String, Set<String>>()
        private val removed = mutableSetOf<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?) = apply { value?.let { pendingString[key] = it } }
        override fun putLong(key: String, value: Long) = apply { pendingLong[key] = value }
        override fun putInt(key: String, value: Int) = apply { pendingInt[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pendingBoolean[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pendingFloat[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) =
            apply { values?.let { pendingSet[key] = it.toSet() } }

        override fun remove(key: String) = apply { removed += key }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean = applyPending()

        override fun apply() {
            applyPending()
        }

        private fun applyPending(): Boolean {
            if (clearAll) {
                strings.clear(); longs.clear(); ints.clear()
                booleans.clear(); floats.clear(); stringSets.clear()
            }
            removed.forEach {
                strings.remove(it); longs.remove(it); ints.remove(it)
                booleans.remove(it); floats.remove(it); stringSets.remove(it)
            }
            strings.putAll(pendingString)
            longs.putAll(pendingLong)
            ints.putAll(pendingInt)
            booleans.putAll(pendingBoolean)
            floats.putAll(pendingFloat)
            stringSets.putAll(pendingSet)
            return true
        }
    }

    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
