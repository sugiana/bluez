package id.agratek.bluez.tools

import android.Manifest
import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.BLUETOOTH_SERVICE
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import id.agratek.bluez.R
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID


private const val serviceName = "BluezChatApp"
private val myUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") // Standard SPP UUID


class DiscoveredDevicesAdapter(
    private val devices: MutableList<BluetoothDevice>,
    private val onItemClicked: (BluetoothDevice) -> Unit
) : RecyclerView.Adapter<DiscoveredDevicesAdapter.DeviceViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_discovered_device, parent, false)
        return DeviceViewHolder(view)
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int) {
        val device = devices[position]
        holder.bind(device, onItemClicked)
    }

    override fun getItemCount(): Int = devices.size

    fun addDevice(device: BluetoothDevice) {
        if (!devices.any { it.address == device.address }) {
            devices.add(device)
            notifyItemInserted(devices.size - 1)
        }
    }

    fun clearDevices() {
        val oldSize = devices.size
        devices.clear()
        notifyItemRangeRemoved(0, oldSize)
    }

    class DeviceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val deviceNameTextView: TextView = itemView.findViewById(R.id.deviceNameTextView)
        private val deviceAddressTextView: TextView = itemView.findViewById(R.id.deviceAddressTextView)

        fun bind(device: BluetoothDevice, onItemClicked: (BluetoothDevice) -> Unit) {
            val deviceAddress = device.address
            val deviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(itemView.context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    device.name ?: "[No Name]"
                } else {
                    "[Name Hidden - No Permission]"
                }
            } else {
                device.name ?: "[No Name]"
            }
            deviceNameTextView.text = deviceName
            deviceAddressTextView.text = deviceAddress
            itemView.setOnClickListener {
                onItemClicked(device)
            }
        }
    }
}


class BluetoothHelper(private val activity: AppCompatActivity) {
    private val tag = "BluetoothHelper"
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var communicationThread: CommunicationThread? = null
    private var clientSocket: BluetoothSocket? = null
    private var bluetoothServerSocket: BluetoothServerSocket? = null
    private var connectThread: ConnectThread? = null
    private var acceptThread: AcceptThread? = null
    private var alertDialog: AlertDialog? = null
    private var discoveredDevicesAdapter: DiscoveredDevicesAdapter
    private var onDiscoverable: ((String) -> Unit)? = null
    private var onConnected: ((BluetoothDevice) -> Unit)? = null
    private var onDisconnected: (() -> Unit)? = null
    private var onDiscoveryStarted: (() -> Unit)? = null
    private var onDiscoveryFinished: (() -> Unit)? = null
    private var onReceiveMessage: ((String) -> Unit)? = null
    private var isConnectingToDevice = false
    private var isServer = true
    private var deviceToBondAndConnect: BluetoothDevice? = null

    private val bondStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action: String? = intent.action
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED == action) {
                val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)

                device?.let {
                    if (it.address == deviceToBondAndConnect?.address) {
                        when (bondState) {
                            BluetoothDevice.BOND_BONDED -> {
                                Log.d(tag, "Bonded with ${getDeviceName(it)}. Now attempting to connect.")
                                connectAfterBonding(it)
                                deviceToBondAndConnect = null
                                activity.unregisterReceiver(this)
                            }
                            BluetoothDevice.BOND_NONE -> {
                                Log.e(tag, "Bonding failed or cancelled for ${getDeviceName(it)}.")
                                deviceToBondAndConnect = null
                                activity.unregisterReceiver(this)
                            }
                            BluetoothDevice.BOND_BONDING -> {
                                Log.d(tag, "Bonding in progress with ${getDeviceName(it)}...")
                            }
                        }
                    }
                }
            }
        }
    }

    private val requestEnableLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()) {
        result ->
        if (result.resultCode == RESULT_OK) {
            if (arePermissionsGranted()) {
                if (isServer) {
                    startServer()
                } else {
                    startDiscovery()
                }
            }
        }
    }

    private val requestPermissionsLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) {
            permissionsGranted ->
            val allPermissionsGranted = permissionsGranted.entries.all { it.value }
            if (allPermissionsGranted) {
                enable()
            }
        }

    private val discoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action: String? = intent.action
            when (action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    device?.let {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            if (ContextCompat.checkSelfPermission(
                                    activity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                                val deviceName = it.name
                                if (deviceName != null) {
                                    discoveredDevicesAdapter.addDevice(it)
                                }
                            }
                        } else {
                            val deviceName = it.name
                            if (deviceName != null) {
                                discoveredDevicesAdapter.addDevice(it)
                            }
                        }
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    onDiscoveryFinished?.invoke()
                    if (!isConnectingToDevice) {
                        showDiscoveredDevicesDialog()
                    }
                }
            }
        }
    }

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action: String? = intent.action
            if (BluetoothAdapter.ACTION_STATE_CHANGED == action) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (state) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        Log.d(tag, "Bluetooth turned off or turning off. Dismissing dialogs and cleaning up.")
                        activity.runOnUiThread {
                            alertDialog?.dismiss()
                            alertDialog = null
                            discoveredDevicesAdapter.clearDevices()
                            isConnectingToDevice = false
                        }
                        close()
                    }
                }
            }
        }
    }

    init {
        discoveredDevicesAdapter = DiscoveredDevicesAdapter(mutableListOf()) { device ->
            alertDialog?.dismiss()
            alertDialog = null
            discoveredDevicesAdapter.clearDevices()
            isConnectingToDevice = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    if (bluetoothAdapter?.isDiscovering == true) {
                        bluetoothAdapter?.cancelDiscovery()
                    }
                }
            } else {
                if (bluetoothAdapter?.isDiscovering == true) {
                    bluetoothAdapter?.cancelDiscovery()
                }
            }
            connectToDevice(device)
        }
        val filter = IntentFilter()
        filter.addAction(BluetoothDevice.ACTION_FOUND)
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        activity.registerReceiver(discoveryReceiver, filter)

        val stateFilter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        activity.registerReceiver(bluetoothStateReceiver, stateFilter)
    }

    fun release() {
        try {
            activity.unregisterReceiver(discoveryReceiver)
        } catch (e: IllegalArgumentException) {
            Log.e(tag, "Receiver discoveryReceiver was not registered: ${e.message}")
        }
        try {
            activity.unregisterReceiver(bluetoothStateReceiver)
        } catch (e: IllegalArgumentException) {
            Log.e(tag, "Receiver bluetoothStateReceiver was not registered: ${e.message}")
        }
        try {
            activity.unregisterReceiver(bondStateReceiver)
        } catch (e: IllegalArgumentException) {
            Log.e(tag, "Receiver bondStateReceiver was not registered: ${e.message}")
        }

        close()
        onDiscoverable = null
        onConnected = null
        onReceiveMessage = null
        onDisconnected = null
        onDiscoveryStarted = null
        onDiscoveryFinished = null
        alertDialog?.dismiss()
        alertDialog = null
    }

    /**
     * Checks if all required Bluetooth permissions are granted.
     * @return true if all permissions are granted, false otherwise.
     */
    fun arePermissionsGranted(): Boolean {
        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION // For discovery
                // BLUETOOTH and BLUETOOTH_ADMIN are implicitly granted if declared for API < 31
            )
        }
        return requiredPermissions.all {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun arePermissionsGrantedForServer(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val requiredPermissions = listOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                )
            return requiredPermissions.all {
                ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
            }
        }
        // For older versions, these are covered by BLUETOOTH and BLUETOOTH_ADMIN in manifest
        return true
    }

    /*
     Refactored bluetoothEnabled to initiate adapter and perform checks, but not start discovery/server directly
     */
    private fun initializeAdapter(): Boolean {
        val bluetoothManager = activity.getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
        return bluetoothAdapter != null
    }

    fun getPermissions(): List<String> {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions
    }

    fun getRequiredPermissions(): List<String> {
        val permissions = getPermissions()
        val requiredPermissions = mutableListOf<String>()
        for (permission in permissions) {
            if (ContextCompat.checkSelfPermission(
                    activity, permission) != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(permission)
            }
        }
        return requiredPermissions
    }

    /**
     * Checks if Bluetooth is enabled and requests the user to enable it if not.
     */
    fun enable() {
        if (bluetoothAdapter?.isEnabled == false) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            requestEnableLauncher.launch(enableBtIntent)
        } else if (bluetoothAdapter?.isEnabled == true && arePermissionsGranted()) {
            if (isServer) {
                startServer()
            }
        }
    }

    fun start(asAServer: Boolean = true) {
        isServer = asAServer
        if (!initializeAdapter()) {
            return
        }
        val permissionsToRequest = getRequiredPermissions()
        if (permissionsToRequest.isNotEmpty()) {
            val permissionsNeeded = getRequiredPermissions()
            requestPermissionsLauncher.launch(permissionsNeeded.toTypedArray())
            return
        }
        enable()
        if (!isServer) {
            startDiscovery()
        }
    }

    /*
     * Server thread to accept incoming connections.
     */
    private inner class AcceptThread() : Thread() {
        private var bluetoothServerSocket: BluetoothServerSocket? = null

        init {
            try {
                bluetoothServerSocket = if (arePermissionsGranted()) {
                    bluetoothAdapter?.listenUsingRfcommWithServiceRecord(serviceName, myUuid)
                } else {
                    bluetoothAdapter?.listenUsingRfcommWithServiceRecord(serviceName, myUuid)
                }
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }

        override fun run() {
            val currentServerSocket = bluetoothServerSocket
            if (currentServerSocket == null) {
                return
            }
            var socket: BluetoothSocket?
            try {
                while (!isInterrupted && bluetoothServerSocket != null) { // Check if server socket is still valid
                    socket = currentServerSocket.accept() // Blocking call
                    socket?.let { acceptedSocket ->
                        synchronized(activity) {
                            closeClientSocket()
                            clientSocket = acceptedSocket
                            communicationThread = CommunicationThread(acceptedSocket)
                            communicationThread?.start()
                            onConnected?.invoke(acceptedSocket.remoteDevice)
                        }
                        // Optionally close server socket if you only want one connection at a time
                        // and are not planning to immediately listen again after this one drops.
                        // For this app, we might want to keep it open or explicitly restart it after disconnect.
                        // For now, let's keep it open, or rely on startServer() to manage it.
                        // currentServerSocket.close() // Decided to manage this via startServer/closeServerSocket
                        // break // Exit loop after one connection
                    }
                }
            } catch (_: IOException) {
            } finally {
                // Server socket is managed by startServer and closeServerSocket now.
                // Do not close it here unless it's a specific local tempServerSocket.
            }
        }

        fun cancel() {
            try {
                interrupt()
                // tempServerSocket?.close() // This was local to init, class member is bluetoothServerSocket
                bluetoothServerSocket?.close() // Close the main server socket
                bluetoothServerSocket = null // Nullify it
            } catch (_: IOException) {
            }
        }
    }

    /**
     * Client thread to connect to a remote device.
     */
    private inner class ConnectThread(private val deviceToConnect: BluetoothDevice) : Thread() {
        private var mmSocket: BluetoothSocket? = null

        init {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                        mmSocket = deviceToConnect.createRfcommSocketToServiceRecord(myUuid)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    mmSocket = deviceToConnect.createRfcommSocketToServiceRecord(myUuid)
                }
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }

        override fun run() {
            if (mmSocket == null) {
                activity.runOnUiThread { isConnectingToDevice = false }
                return
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                        bluetoothAdapter?.cancelDiscovery()
                    }
                } else {
                    @Suppress("DEPRECATION") // cancelDiscovery() is fine here, permission check above handles S+
                    bluetoothAdapter?.cancelDiscovery()
                }
            } catch (_: SecurityException) { // Catch SecurityException from cancelDiscovery
            }
            mmSocket?.let { socket ->
                try {
                    socket.connect()
                    synchronized(activity) {
                        closeClientSocket()
                        clientSocket = socket
                        communicationThread = CommunicationThread(socket)
                        communicationThread?.start()
                    }
                    onConnected?.invoke(deviceToConnect)
                } catch (_: IOException) {
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    if (clientSocket == socket) {
                        clientSocket = null
                    }
                } catch (_: SecurityException) {
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    if (clientSocket == socket) {
                        clientSocket = null
                    }
                } finally {
                    activity.runOnUiThread {
                        isConnectingToDevice = false
                    }
                }
            }
        }

        fun cancel() {
            try {
                interrupt()
                mmSocket?.close()
            } catch (_: IOException) {
            }
        }
    }

    /*
     * Chat
     */
    private inner class CommunicationThread(private val connectedSocket: BluetoothSocket) : Thread() {
        private val inputStream: InputStream?
        private val outputStream: OutputStream?

        init {
            var tempIn: InputStream? = null
            var tempOut: OutputStream? = null
            try {
                tempIn = connectedSocket.inputStream
                tempOut = connectedSocket.outputStream
            } catch (_: IOException) {
            }
            inputStream = tempIn
            outputStream = tempOut
        }

        override fun run() {
            if (inputStream == null) {
                closeClientSocket()
                return
            }
            val buffer = ByteArray(1024)
            var numBytes: Int
            while (!isInterrupted && connectedSocket.isConnected) {
                try {
                    numBytes = inputStream.read(buffer)
                    if (numBytes > 0) {
                        val message = String(buffer, 0, numBytes)
                        onReceiveMessage?.invoke(message)
                    } else if (numBytes == -1) {
                        closeClientSocket()
                        break
                    }
                } catch (_: IOException) {
                    if (!isInterrupted) {
                        if (clientSocket == connectedSocket) {
                            onDisconnected?.invoke()
                        }
                        closeClientSocket()
                    }
                    break
                }
            }
        }

        fun write(bytes: ByteArray) {
            if (outputStream == null || !connectedSocket.isConnected) {
                if (!connectedSocket.isConnected) closeClientSocket()
                return
            }
            try {
                outputStream.write(bytes)
            } catch (_: IOException) {
                closeClientSocket()
            }
        }

        fun cancel() {
            try {
                interrupt()
                inputStream?.close()
                outputStream?.close()
                if (connectedSocket.isConnected) {
                    connectedSocket.close()
                }
            } catch (_: IOException) {
            }
        }
    }

    fun write(message: ByteArray) {
        communicationThread?.write(message)
    }

    private fun showDiscoveredDevicesDialog() {
        if (discoveredDevicesAdapter.itemCount == 0) {
            return
        }
        val builder = AlertDialog.Builder(activity)
        val recyclerView = RecyclerView(activity)
        recyclerView.layoutManager = LinearLayoutManager(activity)
        recyclerView.adapter = discoveredDevicesAdapter
        builder.setView(recyclerView)
        builder.setNegativeButton(getCloseLabel()) { dialog, _ ->
            dialog.dismiss()
        }
        alertDialog = builder.create()
        alertDialog?.show()
    }

    fun getDeviceName(device: BluetoothDevice? = null): String {
        if (device == null) {
            return getNoName()
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return if (ContextCompat.checkSelfPermission(
                        activity,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    device.name ?: activity.getString(R.string.no_name)
                } else {
                    activity.getString(R.string.connection_permission_required)
                }
            } else {
                @Suppress("DEPRECATION")
                return device.name ?: activity.getString(R.string.no_name)
            }
        } catch (_: SecurityException) {
            return activity.getString(R.string.security_error)
        }
    }

    private fun getMyName(): String {
        if (bluetoothAdapter?.isEnabled == true) {
            var localDeviceName: String?
            try {
                localDeviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(
                            activity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                        bluetoothAdapter?.name
                    }
                    else {
                        activity.getString(R.string.connection_permission_required)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    bluetoothAdapter?.name
                }
                if (localDeviceName == null) {
                    return activity.getString(R.string.no_name)
                }
                return localDeviceName
            } catch (_: SecurityException) {
                return activity.getString(R.string.security_error)
            }
        } else {
            return activity.getString(R.string.bluetooth_is_off)
        }
    }

    private val requestDiscoverableLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_CANCELED) {
            startAcceptThread()
            val myName = getMyName()
            onDiscoverable?.invoke(myName)
        }
    }

    private fun startAcceptThread() {
        if (bluetoothAdapter?.isEnabled != true) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                activity, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (acceptThread != null && acceptThread!!.isAlive) {
            // AcceptThread already running, cancelling existing one.
            acceptThread?.cancel()
            acceptThread = null
        }
        closeClientSocket()
        connectThread?.cancel()
        connectThread = null
        closeServerSocket()
        acceptThread = AcceptThread()
        acceptThread?.start()
    }

    fun startServer() {
        if (acceptThread != null && acceptThread!!.isAlive) {
            return
        }
        if (!arePermissionsGrantedForServer()) {
            return
        }
        val discoverableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
        }
        requestDiscoverableLauncher.launch(discoverableIntent)
    }

    private fun closeServerSocket() {
        acceptThread?.cancel() // Ensure the accept thread is stopped before closing its socket
        acceptThread = null
        // The bluetoothServerSocket is closed within AcceptThread.cancel(),
        // but as a safeguard or if AcceptThread wasn't running:
        if (bluetoothServerSocket != null) {
            try {
                bluetoothServerSocket?.close()
            } catch (_: IOException) {
            }
            bluetoothServerSocket = null
        }
    }

    /*
     * Client start discovery process.
     */
    fun startDiscovery() {
        if (bluetoothAdapter?.isDiscovering == true) {
            val canCancelDiscovery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    activity,
                    Manifest.permission.BLUETOOTH_SCAN
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            if (canCancelDiscovery) {
                bluetoothAdapter?.cancelDiscovery()
            } else {
                return
            }
        }
        discoveredDevicesAdapter.clearDevices()
        val discoveryStarted = bluetoothAdapter?.startDiscovery()
        if (discoveryStarted == true) {
            isServer = false
            onDiscoveryStarted?.invoke()
        }
    }

    private fun connectToDevice(device: BluetoothDevice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                activity, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        Log.d(tag, "connectToDevice: Connecting to device: ${device.name}")
        acceptThread?.cancel()
        acceptThread = null
        closeServerSocket()
        closeClientSocket()
        connectThread?.cancel()
        connectThread = null

        when (device.bondState) {
            BluetoothDevice.BOND_BONDED -> {
                connectThread = ConnectThread(device)
                connectThread?.start()
            }
            BluetoothDevice.BOND_NONE -> {
                deviceToBondAndConnect = device
                val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                activity.registerReceiver(bondStateReceiver, filter)

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                            device.createBond()
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        device.createBond()
                    }
                } catch (_: SecurityException) {
                    activity.unregisterReceiver(bondStateReceiver)
                } catch (_: Exception) {
                    activity.unregisterReceiver(bondStateReceiver)
                }
            }
            BluetoothDevice.BOND_BONDING -> {
                deviceToBondAndConnect = device
                val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                activity.registerReceiver(bondStateReceiver, filter)
            }
        }
    }

    private fun connectAfterBonding(device: BluetoothDevice) {
        activity.runOnUiThread {
            isConnectingToDevice = true // Set ini di UI thread
            connectThread = ConnectThread(device)
            connectThread?.start()
        }
    }

    private fun closeClientSocket() {
        communicationThread?.cancel()
        communicationThread = null
        try {
            clientSocket?.close()
        } catch (_: IOException) {
        }
        clientSocket = null
    }

    fun close() {
        closeClientSocket()
        closeServerSocket()
    }

    fun getNoName(): String {
        return ""
    }

    fun getCloseLabel(): String {
        return ""
    }

    fun setOnDiscoverable(callback: (myName: String) -> Unit) {
        onDiscoverable = callback
    }

    fun setOnDiscoveryStarted(callback: () -> Unit) {
        onDiscoveryStarted = callback
    }

    fun setOnDiscoveryFinished(callback: () -> Unit) {
        onDiscoveryFinished = callback
    }

    fun setOnConnected(callback: (remoteDevice: BluetoothDevice) -> Unit) {
        onConnected = callback
    }

    fun setOnDisconnected(callback: () -> Unit) {
        onDisconnected = callback
    }

    fun setOnReceiveMessage(callback: (message: String) -> Unit) {
        onReceiveMessage = callback
    }
}