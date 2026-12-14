package io.github.aeiries.typelink.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors

/**
 * Turns the phone into a Bluetooth HID keyboard using the public
 * BluetoothHidDevice API (Android 9 / API 28+).
 *
 * The phone registers a keyboard SDP record; a host (the PS5) then finds
 * it during its own Bluetooth accessory scan, pairs, and opens the HID
 * connection. The host can also be re-connected from here once it is
 * bonded (see [connect]).
 *
 * Permission contract: every method assumes the caller has already made
 * sure BLUETOOTH_CONNECT is granted on Android 12+ (the activity does);
 * Bluetooth calls fail soft (return false / no-op) when Bluetooth is off
 * or the HID proxy is not ready yet.
 *
 * Threading: HID stack callbacks arrive on [callbackExecutor]; keystrokes
 * are queued on [sendExecutor] so a long message never blocks the UI or
 * the Bluetooth callbacks. State fields are volatile and the [Listener]
 * is always invoked on the main thread.
 */
@RequiresApi(Build.VERSION_CODES.P)
@SuppressLint("MissingPermission") // see permission contract above
class HidKeyboard(context: Context) {

    interface Listener {
        /** Any visible state changed; re-read the state fields and re-render. */
        fun onStateChanged()

        /** A queued send finished. [sent] keystrokes went out, [skipped] characters had no key. */
        fun onSendFinished(sent: Int, skipped: Int)
    }

    var listener: Listener? = null

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val sendExecutor = Executors.newSingleThreadExecutor()

    private val adapter: BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    var registered = false
        private set

    @Volatile
    var connectionState = BluetoothProfile.STATE_DISCONNECTED
        private set

    @Volatile
    var connectedDevice: BluetoothDevice? = null
        private set

    /** Last protocol the host asked for (0 = boot, 1 = report); -1 until it says. */
    @Volatile
    var hostProtocol = -1
        private set

    val bluetoothEnabled: Boolean
        get() = adapter?.isEnabled == true

    val isConnected: Boolean
        get() = connectionState == BluetoothProfile.STATE_CONNECTED && connectedDevice != null

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            this@HidKeyboard.registered = registered
            notifyStateChanged()
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            connectionState = state
            connectedDevice =
                if (state == BluetoothProfile.STATE_DISCONNECTED) null else device
            notifyStateChanged()
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            // Answer input-report reads with the current (all-keys-up) report;
            // anything else is not supported by a plain keyboard.
            val hid = hidDevice ?: return
            if (type == REPORT_TYPE_INPUT) {
                hid.replyReport(device, type, id, ByteArray(REPORT_SIZE))
            } else {
                hid.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
            }
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            // The only output report a keyboard receives is the LED state
            // (Caps Lock etc.). TypeLink doesn't display it, so it's ignored.
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            hostProtocol = protocol.toInt()
            notifyStateChanged()
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            connectionState = BluetoothProfile.STATE_DISCONNECTED
            if (connectedDevice?.address == device.address) connectedDevice = null
            notifyStateChanged()
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = proxy as BluetoothHidDevice
                notifyStateChanged()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = null
                registered = false
                connectionState = BluetoothProfile.STATE_DISCONNECTED
                connectedDevice = null
                notifyStateChanged()
            }
        }
    }

    /** Grab the HID profile proxy. Call once from the activity's onCreate. */
    fun start() {
        val btAdapter = adapter ?: return
        if (hidDevice == null) {
            btAdapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE)
        }
    }

    /** Disconnect, unregister the keyboard SDP record, and release the proxy. */
    fun stop() {
        val hid = hidDevice
        if (hid != null) {
            try {
                connectedDevice?.let { hid.disconnect(it) }
                if (registered) hid.unregisterApp()
            } catch (e: Exception) {
                // Bluetooth stack already gone; nothing to clean up.
            }
            adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        }
        hidDevice = null
        registered = false
        connectionState = BluetoothProfile.STATE_DISCONNECTED
        connectedDevice = null
        callbackExecutor.shutdownNow()
        sendExecutor.shutdownNow()
    }

    /**
     * Register the keyboard SDP record so hosts can find and connect to it.
     * Returns false if the HID proxy isn't ready or Bluetooth is off.
     */
    fun register(): Boolean {
        val hid = hidDevice ?: return false
        if (!bluetoothEnabled) return false
        if (registered) return true

        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            DEVICE_NAME,
            DEVICE_DESCRIPTION,
            DEVICE_PROVIDER,
            BluetoothHidDevice.SUBCLASS1_KEYBOARD,
            REPORT_DESCRIPTOR
        )
        // Best-effort QoS, values from Google's HID samples: 800 kbit/s,
        // 9-byte token bucket, no peak, ~11 ms latency, no retry timeout.
        val qosSettings = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800,
            9,
            0,
            11250,
            BluetoothHidDeviceAppQosSettings.MAX
        )
        // No separate output QoS: the only host->device traffic is the LED
        // report, which the defaults handle.
        return hid.registerApp(sdpSettings, qosSettings, null, callbackExecutor, hidCallback)
    }

    /** Devices already bonded with this phone (e.g. the PS5 after pairing). */
    fun bondedDevices(): List<BluetoothDevice> {
        if (!bluetoothEnabled) return emptyList()
        return try {
            adapter?.bondedDevices?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Ask a bonded host to open the HID connection. The host may still refuse. */
    fun connect(device: BluetoothDevice): Boolean {
        val hid = hidDevice ?: return false
        if (!registered && !register()) return false
        return hid.connect(device)
    }

    fun disconnect() {
        val hid = hidDevice ?: return
        val device = connectedDevice ?: return
        try {
            hid.disconnect(device)
        } catch (e: Exception) {
            // Already gone.
        }
    }

    /**
     * Queue [text] to be typed on the connected host, one keystroke at a
     * time with a short press and gap so hosts don't drop characters.
     * Characters with no US-keyboard key are skipped and counted.
     * The result is reported through [Listener.onSendFinished].
     */
    fun sendText(text: String) {
        sendExecutor.execute {
            val device = connectedDevice
            if (device == null || !isConnected) {
                postSendFinished(sent = 0, skipped = text.length)
                return@execute
            }
            var sent = 0
            var skipped = 0
            for (c in text) {
                val stroke = KeyMap.forChar(c)
                if (stroke == null) {
                    skipped++
                    continue
                }
                if (!pressAndRelease(device, stroke)) {
                    // Connection dropped mid-send; count the rest as skipped.
                    skipped += text.length - sent - skipped
                    break
                }
                sent++
            }
            postSendFinished(sent, skipped)
        }
    }

    /** Queue a single named key (Enter, Backspace, Escape) for the host. */
    fun sendKey(usage: Int) {
        sendExecutor.execute {
            val device = connectedDevice ?: return@execute
            if (!isConnected) return@execute
            pressAndRelease(device, KeyStroke(usage))
        }
    }

    private fun pressAndRelease(device: BluetoothDevice, stroke: KeyStroke): Boolean {
        val hid = hidDevice ?: return false
        val press = ByteArray(REPORT_SIZE)
        press[0] = stroke.modifier.toByte()
        press[2] = stroke.usage.toByte()
        if (!hid.sendReport(device, REPORT_ID, press)) return false
        Thread.sleep(PRESS_MS)
        if (!hid.sendReport(device, REPORT_ID, ByteArray(REPORT_SIZE))) return false
        Thread.sleep(GAP_MS)
        return true
    }

    private fun notifyStateChanged() {
        mainHandler.post { listener?.onStateChanged() }
    }

    private fun postSendFinished(sent: Int, skipped: Int) {
        mainHandler.post { listener?.onSendFinished(sent, skipped) }
    }

    companion object {
        const val DEVICE_NAME = "TypeLink Keyboard"
        private const val DEVICE_DESCRIPTION = "Phone keyboard for PS5"
        private const val DEVICE_PROVIDER = "Aeiries"

        private const val REPORT_ID = 1
        private const val REPORT_SIZE = 8 // modifier, reserved, 6 key slots

        private const val REPORT_TYPE_INPUT: Byte = 1

        private const val PRESS_MS = 28L
        private const val GAP_MS = 18L

        /**
         * Standard USB HID boot-keyboard report descriptor, report ID 1:
         * 8 modifier bits, 1 reserved byte, 5 LED output bits (+padding),
         * and an array of 6 simultaneous key usages (0–101).
         */
        val REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x01,               // Usage Page (Generic Desktop)
            0x09, 0x06,               // Usage (Keyboard)
            0xA1.toByte(), 0x01,      // Collection (Application)
            0x85.toByte(), 0x01,      //   Report ID (1)
            0x05, 0x07,               //   Usage Page (Key Codes)
            0x19, 0xE0.toByte(),      //   Usage Minimum (224: Left Control)
            0x29, 0xE7.toByte(),      //   Usage Maximum (231: Right GUI)
            0x15, 0x00,               //   Logical Minimum (0)
            0x25, 0x01,               //   Logical Maximum (1)
            0x75, 0x01,               //   Report Size (1)
            0x95.toByte(), 0x08,      //   Report Count (8)
            0x81.toByte(), 0x02,      //   Input (Data, Variable, Absolute) — modifiers
            0x95.toByte(), 0x01,      //   Report Count (1)
            0x75, 0x08,               //   Report Size (8)
            0x81.toByte(), 0x01,      //   Input (Constant) — reserved byte
            0x95.toByte(), 0x05,      //   Report Count (5)
            0x75, 0x01,               //   Report Size (1)
            0x05, 0x08,               //   Usage Page (LEDs)
            0x19, 0x01,               //   Usage Minimum (1: Num Lock)
            0x29, 0x05,               //   Usage Maximum (5: Kana)
            0x91.toByte(), 0x02,      //   Output (Data, Variable, Absolute) — LEDs
            0x95.toByte(), 0x01,      //   Report Count (1)
            0x75, 0x03,               //   Report Size (3)
            0x91.toByte(), 0x01,      //   Output (Constant) — LED padding
            0x95.toByte(), 0x06,      //   Report Count (6)
            0x75, 0x08,               //   Report Size (8)
            0x15, 0x00,               //   Logical Minimum (0)
            0x25, 0x65,               //   Logical Maximum (101)
            0x05, 0x07,               //   Usage Page (Key Codes)
            0x19, 0x00,               //   Usage Minimum (0)
            0x29, 0x65,               //   Usage Maximum (101)
            0x81.toByte(), 0x00,      //   Input (Data, Array) — key slots
            0xC0.toByte()             // End Collection
        )
    }
}
