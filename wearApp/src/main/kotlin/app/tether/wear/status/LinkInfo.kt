package app.tether.wear.status

/** Link details for the status screen; written on the BLE thread, read by the UI. */
object LinkInfo {
    @Volatile var detail: String = "service not started"
    @Volatile var mtu: Int = 23
    @Volatile var driftSeconds: Long? = null
    @Volatile var lastHeartbeat: String = "-"
}
