package io.nekohasekai.sagernet.database.preference

import androidx.preference.PreferenceDataStore
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@Suppress("MemberVisibilityCanBePrivate", "unused")
open class RoomPreferenceDataStore(private val kvPairDao: KeyValuePair.Dao) :
    PreferenceDataStore() {

    companion object {
        private val instances = CopyOnWriteArrayList<WeakReference<RoomPreferenceDataStore>>()

        fun invalidateAllCaches() {
            val iterator = instances.iterator()
            for (ref in iterator) {
                val store = ref.get()
                if (store == null) {
                    instances.remove(ref)
                } else {
                    store.invalidateCache()
                }
            }
        }
    }

    init {
        instances.add(WeakReference(this))
    }

    private val cache = ConcurrentHashMap<String, Any>()
    private val NULL_SENTINEL = Any()

    fun invalidateCache() {
        cache.clear()
    }

    private fun readPair(key: String): KeyValuePair? {
        val cached = cache[key]
        if (cached != null) {
            return if (cached === NULL_SENTINEL) null else cached as KeyValuePair
        }
        val pair = kvPairDao[key]
        cache[key] = pair ?: NULL_SENTINEL
        return pair
    }

    /** Room commits the complete list before observers can read the new mode and selection. */
    fun putAll(values: List<KeyValuePair>) {
        kvPairDao.putAll(values)
        for (pair in values) {
            cache[pair.key] = pair
        }
        values.forEach { fireChangeListener(it.key) }
    }

    fun getAll(keys: List<String>) = kvPairDao.getAll(keys)

    fun getBoolean(key: String) = readPair(key)?.boolean
    fun getFloat(key: String) = readPair(key)?.float
    fun getInt(key: String) = readPair(key)?.long?.toInt()
    fun getLong(key: String) = readPair(key)?.long
    fun getString(key: String) = readPair(key)?.string
    fun getStringSet(key: String) = readPair(key)?.stringSet
    fun reset() {
        cache.clear()
        kvPairDao.reset()
    }

    override fun getBoolean(key: String, defValue: Boolean) = getBoolean(key) ?: defValue
    override fun getFloat(key: String, defValue: Float) = getFloat(key) ?: defValue
    override fun getInt(key: String, defValue: Int) = getInt(key) ?: defValue
    override fun getLong(key: String, defValue: Long) = getLong(key) ?: defValue
    override fun getString(key: String, defValue: String?) = getString(key) ?: defValue
    override fun getStringSet(key: String, defValue: MutableSet<String>?) =
        getStringSet(key) ?: defValue

    fun putBoolean(key: String, value: Boolean?) =
        if (value == null) remove(key) else putBoolean(key, value)

    fun putFloat(key: String, value: Float?) =
        if (value == null) remove(key) else putFloat(key, value)

    fun putInt(key: String, value: Int?) =
        if (value == null) remove(key) else putLong(key, value.toLong())

    fun putLong(key: String, value: Long?) = if (value == null) remove(key) else putLong(key, value)
    override fun putBoolean(key: String, value: Boolean) {
        val pair = KeyValuePair(key).put(value)
        kvPairDao.put(pair)
        cache[key] = pair
        fireChangeListener(key)
    }

    override fun putFloat(key: String, value: Float) {
        val pair = KeyValuePair(key).put(value)
        kvPairDao.put(pair)
        cache[key] = pair
        fireChangeListener(key)
    }

    override fun putInt(key: String, value: Int) {
        val pair = KeyValuePair(key).put(value.toLong())
        kvPairDao.put(pair)
        cache[key] = pair
        fireChangeListener(key)
    }

    override fun putLong(key: String, value: Long) {
        val pair = KeyValuePair(key).put(value)
        kvPairDao.put(pair)
        cache[key] = pair
        fireChangeListener(key)
    }

    override fun putString(key: String, value: String?) = if (value == null) remove(key) else {
        val pair = KeyValuePair(key).put(value)
        kvPairDao.put(pair)
        cache[key] = pair
        fireChangeListener(key)
    }

    override fun putStringSet(key: String, values: MutableSet<String>?) =
        if (values == null) remove(key) else {
            val pair = KeyValuePair(key).put(values)
            kvPairDao.put(pair)
            cache[key] = pair
            fireChangeListener(key)
        }

    fun remove(key: String) {
        kvPairDao.delete(key)
        cache[key] = NULL_SENTINEL
        fireChangeListener(key)
    }

    private val listeners = HashSet<OnPreferenceDataStoreChangeListener>()
    private fun fireChangeListener(key: String) {
        val listeners = synchronized(listeners) {
            listeners.toList()
        }
        listeners.forEach { it.onPreferenceDataStoreChanged(this, key) }
    }

    fun registerChangeListener(listener: OnPreferenceDataStoreChangeListener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun unregisterChangeListener(listener: OnPreferenceDataStoreChangeListener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }
}
