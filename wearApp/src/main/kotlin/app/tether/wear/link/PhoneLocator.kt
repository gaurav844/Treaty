package app.tether.wear.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.SharedPreferences
import android.os.ParcelUuid

/** Finds the bonded iPhone: the saved address if still bonded, else the one bonded device with Apple's iAP2 record. */
@SuppressLint("MissingPermission")
class PhoneLocator(private val prefs: SharedPreferences, private val adapter: () -> BluetoothAdapter?) {

    fun find(): BluetoothDevice? {
        val bonded = adapter()?.bondedDevices.orEmpty()
        prefs.getString(KEY_PHONE, null)?.let { a -> bonded.firstOrNull { it.address == a }?.let { return it } }
        return bonded.singleOrNull { d -> d.uuids?.contains(IAP2_UUID) == true }?.also { remember(it) }
    }

    fun remember(d: BluetoothDevice) {
        if (prefs.getString(KEY_PHONE, null) != d.address) prefs.edit().putString(KEY_PHONE, d.address).apply()
    }

    /** True if [d] is (or looks like) the iPhone, so bond events of other devices (the Xiaomi) are ignored. */
    fun isPhone(d: BluetoothDevice): Boolean =
        d.address == prefs.getString(KEY_PHONE, null) || d.uuids?.contains(IAP2_UUID) == true

    private companion object {
        const val KEY_PHONE = "phone_address"
        /** Apple's iAP2 SDP record. */
        val IAP2_UUID: ParcelUuid = ParcelUuid.fromString("00000000-deca-fade-deca-deafdecacafe")
    }
}
