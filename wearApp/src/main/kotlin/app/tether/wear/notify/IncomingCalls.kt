package app.tether.wear.notify

/** The iPhone call currently ringing, shared between the presenter (BLE thread) and the call screen (main thread). */
object IncomingCalls {
    data class Call(
        val uid: Long,
        val caller: String,
        val appName: String,
        val canAnswer: Boolean,
        val canDecline: Boolean,
    )

    @Volatile var current: Call? = null
        private set

    private val listeners = LinkedHashSet<() -> Unit>()

    fun ringing(c: Call) = update(c)

    fun ended(uid: Long) {
        if (current?.uid == uid) update(null)
    }

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners += l }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners -= l }

    private fun update(c: Call?) {
        current = c
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }
}
