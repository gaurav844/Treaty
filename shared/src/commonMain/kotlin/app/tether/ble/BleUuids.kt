package app.tether.ble

/**
 * GATT UUIDs as lowercase strings (common code has no platform UUID type; each platform parses them).
 * Apple service specs: ANCS and AMS (developer.apple.com), CTS 0x1805 (Bluetooth SIG).
 */
object BleUuids {
    private fun sig(short: Int): String = "${short.toString(16).padStart(8, '0')}-0000-1000-8000-00805f9b34fb"

    private fun tether(short: Int): String = "7b37${short.toString(16).padStart(4, '0')}-ef2c-4062-9356-81a06ec80dc8"

    /** PLAN.md §4. */
    val TETHER_SERVICE = tether(0x0001)
    val TETHER_INFO = tether(0x0002)
    val TETHER_CONTROL_POINT = tether(0x0003)
    val TETHER_DATA = tether(0x0004)
    val TETHER_STATUS = tether(0x0005)

    const val ANCS_SERVICE = "7905f431-b5ce-4e99-a40f-4b1e122d00d0"
    const val ANCS_NOTIFICATION_SOURCE = "9fbf120d-6301-42d9-8c58-25e699a21dbd"
    const val ANCS_CONTROL_POINT = "69d1d8f3-45e1-49a8-9821-9bbdfdaad9d9"
    const val ANCS_DATA_SOURCE = "22eac6e9-24d6-4bb5-be44-b36ace7c7bfb"

    const val AMS_SERVICE = "89d3502b-0f36-433a-8ef4-c502ad55f8dc"
    const val AMS_REMOTE_COMMAND = "9b3c81d8-57b1-4a8a-b8df-0e56f7ca51c2"
    const val AMS_ENTITY_UPDATE = "2f7cabce-808d-411f-9a0c-bb92ba96c102"
    const val AMS_ENTITY_ATTRIBUTE = "c6b2f38c-23ab-46d8-a6ab-a3a870bbd5d7"

    val CTS_SERVICE = sig(0x1805)
    val CTS_CURRENT_TIME = sig(0x2A2B)
    val CTS_LOCAL_TIME_INFO = sig(0x2A0F)

    val CCCD = sig(0x2902)
}
