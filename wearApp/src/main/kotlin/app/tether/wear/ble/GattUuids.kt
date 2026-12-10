package app.tether.wear.ble

import app.tether.ble.BleUuids
import java.util.UUID

/** The shared [BleUuids] strings as platform UUIDs. */
object GattUuids {
    private fun u(s: String): UUID = UUID.fromString(s)

    val TETHER_SERVICE: UUID = u(BleUuids.TETHER_SERVICE)
    val TETHER_INFO: UUID = u(BleUuids.TETHER_INFO)
    val ANCS_SERVICE: UUID = u(BleUuids.ANCS_SERVICE)
    val ANCS_NOTIFICATION_SOURCE: UUID = u(BleUuids.ANCS_NOTIFICATION_SOURCE)
    val ANCS_CONTROL_POINT: UUID = u(BleUuids.ANCS_CONTROL_POINT)
    val ANCS_DATA_SOURCE: UUID = u(BleUuids.ANCS_DATA_SOURCE)
    val AMS_SERVICE: UUID = u(BleUuids.AMS_SERVICE)
    val CTS_SERVICE: UUID = u(BleUuids.CTS_SERVICE)
    val CTS_CURRENT_TIME: UUID = u(BleUuids.CTS_CURRENT_TIME)
    val CCCD: UUID = u(BleUuids.CCCD)
}
