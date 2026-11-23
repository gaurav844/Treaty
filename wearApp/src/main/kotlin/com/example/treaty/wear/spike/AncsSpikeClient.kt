package com.example.treaty.wear.spike

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler

/**
 * GATT client towards the iPhone, on the link the iPhone opened to our GATT server.
 * Consumes ANCS (and probes AMS/CTS). All state is confined to [handler]'s thread;
 * binder callbacks are re-posted onto it.
 */
@SuppressLint("MissingPermission") // permissions are checked before the service starts
class AncsSpikeClient(
    private val context: Context,
    private val handler: Handler,
    private val onLinkLost: (reason: String) -> Unit,
) {
    private var gatt: BluetoothGatt? = null
    private var device: BluetoothDevice? = null

    // ---- serialized GATT op queue: Android allows only one outstanding op per connection ----
    private class Op(val name: String, val start: (BluetoothGatt) -> Boolean)

    private val ops = ArrayDeque<Op>()
    private var current: Op? = null
    private val opTimeout = Runnable {
        SpikeStatus.warn("GATT op '${current?.name}' timed out")
        current = null
        next()
    }

    // ---- ANCS state ----
    private sealed interface Request {
        data class Notification(val uid: Long) : Request
        data class App(val appId: String) : Request
    }

    private val reassembler = DataSourceReassembler()
    private val requests = ArrayDeque<Request>()
    private var inFlight: Request? = null
    private val events = HashMap<Long, NotificationSourceEvent>()
    private val appNames = HashMap<String, String>()
    private var preExistingFetched = 0
    private var awaitingBond = false
    private val requestTimeout = Runnable {
        SpikeStatus.warn("ANCS request $inFlight got no complete Data Source response")
        inFlight = null
        reassembler.reset()
        pump()
    }

    val isActive get() = gatt != null

    fun connect(d: BluetoothDevice) {
        if (gatt != null) return
        device = d
        SpikeStatus.log("client: connectGatt to ${d.address} bond=${bondName(d.bondState)}")
        gatt = d.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        if (gatt == null) SpikeStatus.warn("connectGatt returned null")
    }

    fun close() {
        handler.removeCallbacks(opTimeout)
        handler.removeCallbacks(requestTimeout)
        ops.clear(); current = null
        requests.clear(); inFlight = null
        reassembler.reset()
        events.clear()
        preExistingFetched = 0
        awaitingBond = false
        gatt?.close()
        gatt = null
        device = null
        SpikeStatus.ancs = "-"
    }

    fun onBondStateChanged(d: BluetoothDevice, state: Int) {
        // The iPhone uses a resolvable private address; after bonding the stack may report the
        // identity address instead, so with a single phone we don't insist on an exact match.
        if (state == BluetoothDevice.BOND_BONDED && awaitingBond && gatt != null) {
            SpikeStatus.log("client: bonded (${d.address}), subscribing to ANCS")
            awaitingBond = false
            subscribe()
        }
    }

    // ------------------------------------------------------------------------------------------

    private fun enqueue(name: String, start: (BluetoothGatt) -> Boolean) {
        ops.addLast(Op(name, start))
        if (current == null) next()
    }

    private fun next() {
        handler.removeCallbacks(opTimeout)
        val g = gatt ?: return
        val op = ops.removeFirstOrNull() ?: run { current = null; return }
        current = op
        val started = try { op.start(g) } catch (t: Throwable) { SpikeStatus.warn("op ${op.name} threw", t); false }
        if (!started) {
            SpikeStatus.warn("GATT op '${op.name}' failed to start")
            current = null
            handler.post { next() }
            return
        }
        handler.postDelayed(opTimeout, 10_000)
    }

    private fun opDone() {
        current = null
        next()
    }

    private fun onConnected() {
        enqueue("requestMtu") { it.requestMtu(517) }
        enqueue("discoverServices") { it.discoverServices() }
    }

    private fun onServicesDiscovered(g: BluetoothGatt) {
        val has = { u: java.util.UUID -> if (g.getService(u) != null) "yes" else "NO" }
        SpikeStatus.log(
            "discovered ${g.services.size} services: ANCS=${has(BleUuids.ANCS_SERVICE)} " +
                "AMS=${has(BleUuids.AMS_SERVICE)} CTS=${has(BleUuids.CTS_SERVICE)}",
        )
        g.services.forEach { SpikeStatus.log("  svc ${it.uuid}") }
        val d = device ?: return
        if (d.bondState == BluetoothDevice.BOND_BONDED) {
            subscribe()
        } else {
            awaitingBond = true
            val started = d.createBond()
            SpikeStatus.log("client: not bonded, createBond() -> $started (waiting for BOND_BONDED)")
        }
    }

    private fun subscribe() {
        val g = gatt ?: return
        g.getService(BleUuids.CTS_SERVICE)?.getCharacteristic(BleUuids.CTS_CURRENT_TIME)?.let { c ->
            enqueue("read CTS") { it.readCharacteristic(c) }
        }
        val ancs = g.getService(BleUuids.ANCS_SERVICE)
        if (ancs == null) {
            SpikeStatus.warn("ANCS service not present. Is 'Share System Notifications' enabled on the iPhone?")
            SpikeStatus.ancs = "not exposed"
            return
        }
        // Data Source first so no attribute response can be missed, then Notification Source.
        enableNotify(ancs.getCharacteristic(BleUuids.ANCS_DATA_SOURCE), "DataSource")
        enableNotify(ancs.getCharacteristic(BleUuids.ANCS_NOTIFICATION_SOURCE), "NotificationSource")
    }

    private fun enableNotify(c: BluetoothGattCharacteristic?, name: String) {
        if (c == null) { SpikeStatus.warn("ANCS characteristic $name missing"); return }
        enqueue("CCCD $name") { g ->
            g.setCharacteristicNotification(c, true)
            val d = c.getDescriptor(BleUuids.CCCD) ?: return@enqueue false
            writeDescriptor(g, d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        }
    }

    // ---- ANCS request pump: one Control Point request in flight at a time ----

    private fun queue(r: Request) {
        if (r == inFlight || r in requests) return
        requests.addLast(r)
        pump()
    }

    private fun pump() {
        if (inFlight != null) return
        val cp = gatt?.getService(BleUuids.ANCS_SERVICE)?.getCharacteristic(BleUuids.ANCS_CONTROL_POINT) ?: return
        val r = requests.removeFirstOrNull() ?: return
        inFlight = r
        val payload = when (r) {
            is Request.Notification -> {
                reassembler.expect(NOTIFICATION_ATTRS.size)
                AncsCommands.getNotificationAttributes(r.uid, NOTIFICATION_ATTRS)
            }
            is Request.App -> {
                reassembler.expect(1)
                AncsCommands.getAppAttributes(r.appId, listOf(Ancs.APP_ATTR_DISPLAY_NAME))
            }
        }
        handler.postDelayed(requestTimeout, 5_000)
        enqueue("ControlPoint $r") { writeCharacteristic(it, cp, payload) }
    }

    private fun onNotificationSource(value: ByteArray) {
        val ev = try { NotificationSourceEvent.decode(value) } catch (t: Throwable) {
            SpikeStatus.warn("bad Notification Source ${value.toHex()}", t); return
        }
        SpikeStatus.log("NS $ev")
        when (ev.eventId) {
            Ancs.EVENT_ADDED, Ancs.EVENT_MODIFIED -> {
                events[ev.uid] = ev
                if (ev.isPreExisting && preExistingFetched++ >= MAX_PRE_EXISTING_FETCH) return
                queue(Request.Notification(ev.uid))
            }
            Ancs.EVENT_REMOVED -> {
                events.remove(ev.uid)
                SpikeStatus.log("ANCS REMOVED uid=${ev.uid}")
            }
        }
    }

    private fun onDataSource(value: ByteArray) {
        val res = try { reassembler.feed(value) } catch (t: Throwable) {
            SpikeStatus.warn("bad Data Source fragment ${value.toHex()}", t)
            handler.removeCallbacks(requestTimeout); inFlight = null; pump()
            return
        } ?: return
        handler.removeCallbacks(requestTimeout)
        inFlight = null
        when (res) {
            is AncsResponse.NotificationAttributes -> {
                val ev = events[res.uid]
                val a = res.attrs
                val appId = a[Ancs.ATTR_APP_IDENTIFIER].orEmpty()
                val line = buildString {
                    append("ANCS ${ev?.let { Ancs.eventName(it.eventId) } ?: "?"} uid=${res.uid}")
                    append(" cat=${ev?.let { Ancs.categoryName(it.categoryId) } ?: "?"}")
                    append(" flags=${ev?.let { Ancs.flagsString(it.flags) } ?: "?"}")
                    append(" app=$appId")
                    appNames[appId]?.let { append(" (\"$it\")") }
                    append(" title=\"${a[Ancs.ATTR_TITLE].orEmpty()}\"")
                    a[Ancs.ATTR_SUBTITLE]?.takeIf { it.isNotEmpty() }?.let { append(" subtitle=\"$it\"") }
                    append(" msg=\"${a[Ancs.ATTR_MESSAGE].orEmpty().replace('\n', ' ')}\"")
                    append(" date=${a[Ancs.ATTR_DATE].orEmpty()}")
                    val pos = a[Ancs.ATTR_POSITIVE_ACTION_LABEL].orEmpty()
                    val neg = a[Ancs.ATTR_NEGATIVE_ACTION_LABEL].orEmpty()
                    if (pos.isNotEmpty() || neg.isNotEmpty()) append(" actions=[+\"$pos\" -\"$neg\"]")
                }
                SpikeStatus.log(line)
                SpikeStatus.ancs = "last: $appId \"${a[Ancs.ATTR_TITLE].orEmpty()}\""
                if (appId.isNotEmpty() && appId !in appNames) queue(Request.App(appId))
            }
            is AncsResponse.AppAttributes -> {
                val name = res.attrs[Ancs.APP_ATTR_DISPLAY_NAME].orEmpty()
                appNames[res.appId] = name
                SpikeStatus.log("APP ${res.appId} = \"$name\"")
            }
        }
        pump()
    }

    // ---- callbacks (binder thread -> handler thread) ----

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        SpikeStatus.log("client: connected (status=$status)")
                        onConnected()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        SpikeStatus.log("client: disconnected (status=$status)")
                        close()
                        onLinkLost("client disconnected status=$status")
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                SpikeStatus.mtu = mtu
                SpikeStatus.log("client: MTU=$mtu (status=$status)")
                opDone()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) onServicesDiscovered(g)
                else SpikeStatus.warn("service discovery failed status=$status")
                opDone()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post {
                val which = if (d.characteristic.uuid == BleUuids.ANCS_DATA_SOURCE) "DataSource" else "NotificationSource"
                when {
                    status == BluetoothGatt.GATT_SUCCESS -> {
                        SpikeStatus.log("subscribed to ANCS $which")
                        if (d.characteristic.uuid == BleUuids.ANCS_NOTIFICATION_SOURCE) SpikeStatus.ancs = "subscribed"
                        opDone()
                    }
                    status in AUTH_FAILURES -> {
                        SpikeStatus.log("CCCD $which -> auth required (status=$status); bonding then retrying")
                        handler.removeCallbacks(opTimeout)
                        ops.clear()
                        current = null
                        awaitingBond = true
                        val d0 = device
                        if (d0?.bondState == BluetoothDevice.BOND_BONDED) {
                            // Stale bond (e.g. iPhone forgot us): R11. Spike just reports it.
                            SpikeStatus.warn("auth failure while bonded: remove the bond on both devices and re-pair")
                        } else if (d0?.bondState == BluetoothDevice.BOND_NONE) {
                            d0.createBond()
                        }
                    }
                    else -> {
                        SpikeStatus.warn("CCCD $which write failed status=$status")
                        opDone()
                    }
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (c.uuid == BleUuids.ANCS_CONTROL_POINT && status != BluetoothGatt.GATT_SUCCESS) {
                    SpikeStatus.warn("ANCS Control Point error ${Ancs.errorName(status)} for $inFlight")
                    handler.removeCallbacks(requestTimeout)
                    inFlight = null
                    reassembler.reset()
                    opDone()
                    pump()
                } else {
                    opDone()
                }
            }
        }

        // API 33+ variant (does not call super, so the deprecated one below isn't invoked twice)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handler.post { handleRead(c, value.copyOf(), status) }
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val v = c.value?.copyOf() ?: ByteArray(0)
            handler.post { handleRead(c, v, status) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handler.post { handleChanged(c, value.copyOf()) }
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value?.copyOf() ?: ByteArray(0)
            handler.post { handleChanged(c, v) }
        }
    }

    private fun handleRead(c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        if (c.uuid == BleUuids.CTS_CURRENT_TIME) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val t = runCatching { CurrentTime.decode(value).toString() }.getOrElse { value.toHex() }
                SpikeStatus.log("CTS iPhone time: $t | watch: ${java.time.LocalDateTime.now().withNano(0)}")
            } else {
                SpikeStatus.warn("CTS read failed status=$status")
            }
        }
        opDone()
    }

    private fun handleChanged(c: BluetoothGattCharacteristic, value: ByteArray) {
        when (c.uuid) {
            BleUuids.ANCS_NOTIFICATION_SOURCE -> onNotificationSource(value)
            BleUuids.ANCS_DATA_SOURCE -> onDataSource(value)
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run { d.value = v; g.writeDescriptor(d) }
        }

    private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT // ANCS CP requires write-with-response
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, v, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run { c.writeType = type; c.value = v; g.writeCharacteristic(c) }
        }
    }

    companion object {
        private const val MAX_PRE_EXISTING_FETCH = 10

        // 5 insufficient authentication, 8 insufficient authorization, 15 insufficient encryption, 137 auth fail
        private val AUTH_FAILURES = setOf(5, 8, 15, 137)

        val NOTIFICATION_ATTRS = listOf(
            AttrRequest(Ancs.ATTR_APP_IDENTIFIER),
            AttrRequest(Ancs.ATTR_TITLE, 64),
            AttrRequest(Ancs.ATTR_SUBTITLE, 64),
            AttrRequest(Ancs.ATTR_MESSAGE, 256),
            AttrRequest(Ancs.ATTR_DATE),
            AttrRequest(Ancs.ATTR_POSITIVE_ACTION_LABEL),
            AttrRequest(Ancs.ATTR_NEGATIVE_ACTION_LABEL),
        )

        fun bondName(s: Int) = when (s) {
            BluetoothDevice.BOND_NONE -> "none"
            BluetoothDevice.BOND_BONDING -> "bonding"
            BluetoothDevice.BOND_BONDED -> "bonded"
            else -> "?($s)"
        }
    }
}
