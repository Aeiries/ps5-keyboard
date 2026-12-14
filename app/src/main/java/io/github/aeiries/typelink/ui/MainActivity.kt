package io.github.aeiries.typelink.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.aeiries.typelink.R
import io.github.aeiries.typelink.hid.HidKeyboard
import io.github.aeiries.typelink.hid.KeyMap

class MainActivity : AppCompatActivity(), HidKeyboard.Listener {

    private var hid: HidKeyboard? = null

    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var btnPair: Button
    private lateinit var bondedList: LinearLayout
    private lateinit var inputText: EditText
    private lateinit var liveSwitch: SwitchCompat
    private lateinit var btnSend: Button
    private lateinit var btnEnter: Button
    private lateinit var btnBackspace: Button
    private lateinit var btnEsc: Button
    private lateinit var btnClear: Button

    /** True while the app itself edits the compose field, so the live-typing watcher stays quiet. */
    private var suppressLive = false

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshUi()
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshUi()
        }

    private val discoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            // For ACTION_REQUEST_DISCOVERABLE the result code is the number of
            // seconds the phone stays discoverable, or RESULT_CANCELED (0).
            val seconds = result.resultCode
            if (seconds > 0) {
                toast("Pairable for ${seconds / 60} minutes — now pick this phone on the PS5.")
            } else {
                toast("Discoverability was cancelled.")
            }
            refreshUi()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Android 15 draws edge-to-edge: keep content clear of the status
        // and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootScroll)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        statusText = findViewById(R.id.statusText)
        statusHint = findViewById(R.id.statusHint)
        btnPair = findViewById(R.id.btnPair)
        bondedList = findViewById(R.id.bondedList)
        inputText = findViewById(R.id.inputText)
        liveSwitch = findViewById(R.id.liveSwitch)
        btnSend = findViewById(R.id.btnSend)
        btnEnter = findViewById(R.id.btnEnter)
        btnBackspace = findViewById(R.id.btnBackspace)
        btnEsc = findViewById(R.id.btnEsc)
        btnClear = findViewById(R.id.btnClear)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            hid = HidKeyboard(this).also {
                it.listener = this
                it.start()
            }
        }

        btnPair.setOnClickListener { onPairButton() }
        btnSend.setOnClickListener { onSend() }
        btnEnter.setOnClickListener { hid?.sendKey(KeyMap.KEY_ENTER) }
        btnBackspace.setOnClickListener { hid?.sendKey(KeyMap.KEY_BACKSPACE) }
        btnEsc.setOnClickListener { hid?.sendKey(KeyMap.KEY_ESCAPE) }
        btnClear.setOnClickListener {
            suppressLive = true
            inputText.text?.clear()
            suppressLive = false
        }
        liveSwitch.setOnCheckedChangeListener { _, _ -> refreshUi() }
        inputText.addTextChangedListener(liveWatcher)

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onDestroy() {
        hid?.stop()
        hid = null
        super.onDestroy()
    }

    // ---- HidKeyboard.Listener ------------------------------------------

    override fun onStateChanged() = refreshUi()

    override fun onSendFinished(sent: Int, skipped: Int) {
        refreshUi()
        // In live mode this fires for every typed chunk — stay silent and
        // never clear the field mid-typing. Batch sends (Send button) only
        // happen with live mode off, so they still get their toast + clear.
        if (liveSwitch.isChecked) return
        when {
            sent > 0 && skipped > 0 -> {
                toast("Sent $sent characters — $skipped had no key on a US keyboard and were skipped.")
                clearCompose()
            }
            sent > 0 -> {
                toast("Sent.")
                clearCompose()
            }
            else -> toast("Couldn't send — check the connection to the PS5.")
        }
    }

    // ---- actions ---------------------------------------------------------

    private fun onPairButton() {
        val h = hid ?: return
        if (!hasConnectPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
            return
        }
        if (!h.bluetoothEnabled) {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        if (h.isConnected) {
            h.disconnect()
            refreshUi()
            return
        }
        if (!h.register()) {
            toast("Bluetooth is still warming up — give it a second and tap again.")
            return
        }
        // Ask the system to make the phone discoverable so the PS5's
        // Bluetooth Accessories scan can see it.
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
        }
        discoverableLauncher.launch(intent)
    }

    private fun onSend() {
        val h = hid
        if (h == null || !h.isConnected) {
            toast("Not connected to the PS5 yet.")
            return
        }
        val text = inputText.text?.toString().orEmpty()
        if (text.isEmpty()) {
            toast("Type a message first.")
            return
        }
        btnSend.isEnabled = false
        h.sendText(text)
    }

    private fun clearCompose() {
        suppressLive = true
        inputText.text?.clear()
        suppressLive = false
    }

    // ---- live typing ------------------------------------------------------

    /**
     * "Type live" mode: mirror edits in the compose field to the host.
     * Insertions are sent as-is; deletions become that many Backspaces;
     * a replace (autocorrect) becomes Backspaces + the replacement text.
     * Editing in the middle of earlier text can't be mirrored faithfully —
     * the host only ever sees keystrokes in order — so live mode is best
     * for straight-ahead typing.
     */
    private val liveWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (suppressLive || !liveSwitch.isChecked) return
            val h = hid ?: return
            if (!h.isConnected) return
            if (before > 0) repeat(before) { h.sendKey(KeyMap.KEY_BACKSPACE) }
            if (count > 0 && s != null && start + count <= s.length) {
                h.sendText(s.subSequence(start, start + count).toString())
            }
        }

        override fun afterTextChanged(s: Editable?) = Unit
    }

    // ---- UI state ---------------------------------------------------------

    @SuppressLint("MissingPermission") // device names are read only after the permission check below
    private fun refreshUi() {
        val h = hid
        val connected = h?.isConnected == true

        // Send and the host keys only make sense with a live connection.
        // In live mode the Send button steps aside: text already goes out
        // as it's typed, and Send would double it.
        btnSend.isEnabled = connected && !liveSwitch.isChecked
        btnEnter.isEnabled = connected
        btnBackspace.isEnabled = connected
        btnEsc.isEnabled = connected

        when {
            h == null -> {
                statusText.text = "Status: Not supported"
                statusHint.text =
                    "Bluetooth keyboard mode needs Android 9 or newer — this phone is on an older version."
                btnPair.text = "Make pairable / Connect"
                btnPair.isEnabled = false
            }
            !hasConnectPermission() -> {
                statusText.text = "Status: Bluetooth permission needed"
                statusHint.text =
                    "TypeLink needs Bluetooth permission to act as a keyboard. No data leaves the phone."
                btnPair.text = "Allow Bluetooth"
                btnPair.isEnabled = true
            }
            !h.bluetoothEnabled -> {
                statusText.text = "Status: Bluetooth is off"
                statusHint.text = "Turn Bluetooth on so the PS5 can find this phone."
                btnPair.text = "Turn on Bluetooth"
                btnPair.isEnabled = true
            }
            connected -> {
                val name = try {
                    h.connectedDevice?.name
                } catch (e: SecurityException) {
                    null
                }
                statusText.text = "Status: Connected to ${name ?: "PS5"}"
                statusHint.text =
                    "Type below and tap Send — the keystrokes go straight to the console."
                btnPair.text = "Disconnect"
                btnPair.isEnabled = true
            }
            h.connectionState == BluetoothProfile.STATE_CONNECTING -> {
                statusText.text = "Status: Connecting…"
                statusHint.text = "Hang on — the PS5 and the phone are shaking hands."
                btnPair.text = "Make pairable / Connect"
                btnPair.isEnabled = true
            }
            h.registered -> {
                statusText.text = "Status: Not paired"
                statusHint.text =
                    "This phone is registered as a keyboard. Tap the button to make it pairable, then pick it on the PS5."
                btnPair.text = "Make pairable / Connect"
                btnPair.isEnabled = true
            }
            else -> {
                statusText.text = "Status: Not paired"
                statusHint.text = "Tap the button below, then pick this phone on the PS5."
                btnPair.text = "Make pairable / Connect"
                btnPair.isEnabled = true
            }
        }
        renderBondedDevices()
    }

    @SuppressLint("MissingPermission") // guarded by hasConnectPermission() below
    private fun renderBondedDevices() {
        bondedList.removeAllViews()
        val h = hid ?: return
        if (!hasConnectPermission() || h.isConnected) return
        val devices = try {
            h.bondedDevices()
        } catch (e: SecurityException) {
            return
        }
        if (devices.isEmpty()) return

        val label = TextView(this).apply {
            text = "Already paired with this phone — tap to reconnect:"
            setPadding(0, 12, 0, 0)
        }
        bondedList.addView(label)
        devices.forEach { device ->
            val name = try {
                device.name
            } catch (e: SecurityException) {
                null
            }
            val button = Button(this).apply {
                text = "Connect to ${name ?: device.address}"
                setOnClickListener {
                    if (h.connect(device)) {
                        toast("Connecting…")
                    } else {
                        toast("Couldn't start the connection — try making the phone pairable instead.")
                    }
                }
            }
            bondedList.addView(button)
        }
    }

    // ---- helpers -----------------------------------------------------------

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val DISCOVERABLE_SECONDS = 300
    }
}
