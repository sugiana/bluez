package id.agratek.bluez

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var chatRecyclerView: RecyclerView
    private lateinit var messageEditText: EditText
    private lateinit var sendButton: Button
    private lateinit var scanButton: Button
    private lateinit var disconnectButton: Button // Added
    private lateinit var bluetoothMacAddressTextView: TextView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var discoveredDevicesAdapter: DiscoveredDevicesAdapter
    private var alertDialog: AlertDialog? = null

    private var bluetoothAdapter: BluetoothAdapter? = null
    private val requestBluetoothPermissions = 2 // Renamed from REQUEST_BLUETOOTH_PERMISSIONS

    private val tag = "MainActivityBluez"
    private val serviceName = "BluezChatApp" // Renamed from SERVICE_NAME
    private val myUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB") // Standard SPP UUID

    private var bluetoothServerSocket: BluetoothServerSocket? = null
    private var clientSocket: BluetoothSocket? = null
    private var acceptThread: AcceptThread? = null
    private var connectThread: ConnectThread? = null
    private var communicationThread: CommunicationThread? = null


    private val requestBluetoothEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            Toast.makeText(this, getString(R.string.bluetooth_enabled), Toast.LENGTH_SHORT).show()
            if (arePermissionsGranted()) {
                startServer()
            }
        } else {
            Toast.makeText(this,
                getString(R.string.bluetooth_is_not_activated), Toast.LENGTH_LONG).show()
        }
    }

    private val requestLocationEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (isLocationEnabled()) {
            Toast.makeText(this, getString(R.string.location_services_enabled), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this,
                getString(R.string.location_services_is_still_disabled), Toast.LENGTH_LONG).show()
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
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                                val deviceName = it.name
                                if (deviceName != null) {
                                    discoveredDevicesAdapter.addDevice(it)
                                }
                            } else {
                                Log.w(tag, "BLUETOOTH_CONNECT permission not granted to get device name.")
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
                    scanButton.isEnabled = true
                    Toast.makeText(this@MainActivity,
                        getString(R.string.scanning_complete), Toast.LENGTH_SHORT).show()
                    showDiscoveredDevicesDialog()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        chatRecyclerView = findViewById(R.id.chatRecyclerView)
        messageEditText = findViewById(R.id.messageEditText)
        sendButton = findViewById(R.id.sendButton)
        scanButton = findViewById(R.id.scan_button)
        disconnectButton = findViewById(R.id.disconnect_button) // Added
        bluetoothMacAddressTextView = findViewById(R.id.bluetooth_mac_address_textview)

        chatRecyclerView.layoutManager = LinearLayoutManager(this)
        chatAdapter = ChatAdapter(mutableListOf())
        chatRecyclerView.adapter = chatAdapter

        discoveredDevicesAdapter = DiscoveredDevicesAdapter(mutableListOf()) { device ->
            alertDialog?.dismiss()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    if (bluetoothAdapter?.isDiscovering == true) {
                        bluetoothAdapter?.cancelDiscovery()
                        Log.d(tag, "Discovery cancelled before connecting.")
                    }
                } else {
                    Log.w(tag, "BLUETOOTH_SCAN permission not granted to cancel discovery.")
                }
            } else {
                 if (bluetoothAdapter?.isDiscovering == true) {
                    bluetoothAdapter?.cancelDiscovery()
                    Log.d(tag, "Discovery cancelled before connecting.")
                }
            }

            val deviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    device.name ?: getString(R.string.unknown_device)
                } else {
                    getString(R.string.hidden_device_no_permission)
                }
            } else {
                device.name ?: getString(R.string.unknown_device)
            }
            Toast.makeText(this, getString(R.string.choosing_device, deviceName), Toast.LENGTH_SHORT).show()
            connectToDevice(device)
        }

        sendButton.setOnClickListener {
            val message = messageEditText.text.toString()
            if (message.isNotEmpty()) {
                messageEditText.setText("")
                val chatMessage = ChatMessage(message, true)
                chatAdapter.addMessage(chatMessage)
                chatRecyclerView.scrollToPosition(chatAdapter.itemCount - 1)

                if (communicationThread != null && clientSocket?.isConnected == true) {
                    communicationThread?.write(message.toByteArray())
                } else {
                    Toast.makeText(this,
                        getString(R.string.no_active_connections), Toast.LENGTH_SHORT).show()
                }
            }
        }

        scanButton.setOnClickListener {
            if (bluetoothAdapter?.isEnabled == false) {
                Toast.makeText(this,
                    getString(R.string.activate_bluetooth_first), Toast.LENGTH_SHORT).show()
                enableBluetooth()
                return@setOnClickListener
            }

            val scanPermissionGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            }

            if (!scanPermissionGranted) {
                Toast.makeText(this,
                    getString(R.string.bluetooth_scanning_permission_is_required), Toast.LENGTH_LONG).show()
                checkAndRequestBluetoothPermissions()
                return@setOnClickListener
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                if (!isLocationEnabled()) {
                    Toast.makeText(this,
                        getString(R.string.location_services_needed), Toast.LENGTH_LONG).show()
                    promptEnableLocation()
                    scanButton.isEnabled = true // Keep scan button enabled until location is on
                    return@setOnClickListener
                }
            }
            
             if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                 Toast.makeText(this,
                     getString(R.string.bluetooth_connect_permission_is_required), Toast.LENGTH_LONG).show()
                 checkAndRequestBluetoothPermissions()
                 return@setOnClickListener
            }


            if (bluetoothAdapter?.isDiscovering == true) {
                val canCancelDiscovery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }

                if (canCancelDiscovery) {
                    bluetoothAdapter?.cancelDiscovery()
                    Toast.makeText(this,
                        getString(R.string.previous_scan_stopped), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this,
                        getString(R.string.bluetooth_scan_permission_is_required_to_stop_scanning), Toast.LENGTH_SHORT).show()
                    checkAndRequestBluetoothPermissions()
                    return@setOnClickListener
                }
            }

            discoveredDevicesAdapter.clearDevices()
            scanButton.isEnabled = false // Disable scan button during scan
            
            val discoveryStarted = bluetoothAdapter?.startDiscovery()
            if (discoveryStarted == true) {
                Toast.makeText(this, getString(R.string.scan_device), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.scan_failed), Toast.LENGTH_LONG).show()
                scanButton.isEnabled = true // Re-enable if scan failed to start
                 checkAndRequestBluetoothPermissions() // Check permissions again if failed
            }
        }
        
        disconnectButton.setOnClickListener { // Added
            closeClientSocket()
            startServer() // Restart server to listen for new connections
            // updateMacAddressDisplay(null) will be called by closeClientSocket and startServer
            // which handles button visibility.
            Toast.makeText(this, getString(R.string.disconnected_ready_to_scan), Toast.LENGTH_SHORT).show()
        }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val newPaddingBottom = max(systemBars.bottom, imeInsets.bottom)

            v.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                newPaddingBottom
            )
            insets
        }

        val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        if (bluetoothAdapter == null) {
            Toast.makeText(this,
                getString(R.string.this_device_does_not_support_bluetooth), Toast.LENGTH_LONG).show()
            finish()
            return
        }

        checkAndRequestBluetoothPermissions()

        val filter = IntentFilter()
        filter.addAction(BluetoothDevice.ACTION_FOUND)
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        registerReceiver(discoveryReceiver, filter)

        if (bluetoothAdapter?.isEnabled == true && arePermissionsGranted()) {
            startServer()
        }
        // Initialize MAC Address TextView and button visibility
        updateMacAddressDisplay(null)
    }
    
    private fun isLocationEnabled(): Boolean {
        val locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun promptEnableLocation() {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.location_services_needs_to_be_enabled))
            .setPositiveButton(getString(R.string.location_settings)) { _, _ ->
                val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                requestLocationEnableLauncher.launch(intent)
            }
            .setNegativeButton(getString(R.string.cancel)) { dialog, _ ->
                dialog.dismiss()
                Toast.makeText(
                    this,
                    getString(R.string.scanning_was_cancelled),
                    Toast.LENGTH_SHORT
                ).show()
                 scanButton.isEnabled = true // Re-enable scan button if location is cancelled
            }
            .show()
    }


    private fun enableBluetooth() {
        if (bluetoothAdapter?.isEnabled == false) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            requestBluetoothEnableLauncher.launch(enableBtIntent)
        } else if (bluetoothAdapter?.isEnabled == true && arePermissionsGranted()) {
             startServer()
        }
    }

    private fun arePermissionsGranted(): Boolean {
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
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }


    private fun checkAndRequestBluetoothPermissions() {
        val permissionsToRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
        } else {
            // For older versions, ACCESS_FINE_LOCATION is needed for discovery.
            // BLUETOOTH and BLUETOOTH_ADMIN are handled by Android if declared in manifest.
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissionsToRequest.toTypedArray(), requestBluetoothPermissions)
        } else if (bluetoothAdapter?.isEnabled == true){
            // All permissions granted, Bluetooth is enabled, start server if not already
             if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !isLocationEnabled()) {
                // For older versions, also check location if starting server here
                 promptEnableLocation() // Prompt if location needed for server/scan
                 startServer() // Start server anyway, it might work or user enables location
            } else {
                startServer()
            }
        } else if (bluetoothAdapter?.isEnabled == false){
            enableBluetooth()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestBluetoothPermissions) {
            var allGranted = true
            grantResults.forEachIndexed { index, result ->
                if (result != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false
                    Log.w(tag, "Permission denied: ${permissions[index]}")
                }
            }

            if (allGranted) {
                Toast.makeText(this,
                    getString(R.string.all_requested_bluetooth_permissions), Toast.LENGTH_SHORT).show()
                if (bluetoothAdapter?.isEnabled == true) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !isLocationEnabled()) {
                         Toast.makeText(this,
                             getString(R.string.permission_is_granted), Toast.LENGTH_LONG).show()
                         // Do not start server if location is still off and needed. Let user initiate scan or enable location.
                    }
                    startServer() // Start server if all permissions granted and BT is on
                } else {
                    enableBluetooth()
                }
            } else {
                Toast.makeText(this,
                    getString(R.string.some_bluetooth_permissions_are_denied), Toast.LENGTH_LONG).show()
                if (permissions.contains(Manifest.permission.ACCESS_FINE_LOCATION) &&
                    grantResults[permissions.indexOf(Manifest.permission.ACCESS_FINE_LOCATION)] != PackageManager.PERMISSION_GRANTED &&
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    Toast.makeText(this,
                        getString(R.string.locationo_permission_is_important), Toast.LENGTH_LONG).show()
                }
                 if (permissions.contains(Manifest.permission.BLUETOOTH_SCAN) && 
                    grantResults[permissions.indexOf(Manifest.permission.BLUETOOTH_SCAN)] != PackageManager.PERMISSION_GRANTED &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Toast.makeText(this,
                        getString(R.string.bluetooth_scan_permission), Toast.LENGTH_LONG).show()
                }
                 // Ensure scan button is re-enabled if permissions crucial for scanning are denied
                scanButton.isEnabled = true 
                updateMacAddressDisplay(null) // Reflect that we are not connected
            }
        }
    }

    private fun showDiscoveredDevicesDialog() {
        if (discoveredDevicesAdapter.itemCount == 0) {
            Toast.makeText(this, getString(R.string.no_new_devices), Toast.LENGTH_SHORT).show()
            scanButton.isEnabled = true // Re-enable scan if no devices found
            return
        }

        val builder = AlertDialog.Builder(this)
        builder.setTitle(getString(R.string.select_bluetooth_device))

        val recyclerView = RecyclerView(this)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = discoveredDevicesAdapter

        builder.setView(recyclerView)
        builder.setNegativeButton(getString(R.string.close)) { dialog, _ ->
            dialog.dismiss()
            scanButton.isEnabled = true // Re-enable scan if dialog is closed
        }
        alertDialog = builder.create()
        alertDialog?.show()
    }

    private fun startServer() {
        Log.d(tag, "startServer: Attempting to start server.")
        if (acceptThread != null && acceptThread!!.isAlive) {
             Log.d(tag, "startServer: AcceptThread already running.")
            updateMacAddressDisplay(null) // Ensure UI is updated to server state
            return
        }
         if (!arePermissionsGrantedForServer()) {
            Toast.makeText(this,
                getString(R.string.the_bluetooth_server_not_granted), Toast.LENGTH_LONG).show()
            checkAndRequestBluetoothPermissions() // Re-check permissions
            updateMacAddressDisplay(null) // Reflect that server cannot start
            return
        }

        closeClientSocket() // Ensure any existing client connection is closed first
        connectThread?.cancel()
        connectThread = null
        
        // closeServerSocket() // Close existing server socket before creating new one
        acceptThread?.cancel() // Cancel any existing accept thread first
        acceptThread = null


        acceptThread = AcceptThread()
        acceptThread?.start()
        updateMacAddressDisplay(null) // Update UI to show server is listening
    }

    private fun arePermissionsGrantedForServer(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        } else {
            // For older versions, these are covered by BLUETOOTH and BLUETOOTH_ADMIN in manifest
            true
        }
    }


    private fun connectToDevice(device: BluetoothDevice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this,
                getString(R.string.bluetooth_connect_permission_is_required_to_connect), Toast.LENGTH_LONG).show()
            scanButton.isEnabled = true // Allow scanning again if connection fails due to permissions
            return
        }

        acceptThread?.cancel() // Stop server mode if running
        acceptThread = null
        closeServerSocket() // Close server socket as we are becoming a client
        
        closeClientSocket() // Close any existing client connection
        connectThread?.cancel() // Cancel previous connection attempt
        
        connectThread = ConnectThread(device)
        connectThread?.start()
        // Button visibility will be updated by ConnectThread via updateMacAddressDisplay
    }

    private fun updateMacAddressDisplay(connectedDevice: BluetoothDevice?) {
        runOnUiThread {
            if (clientSocket != null && clientSocket!!.isConnected && connectedDevice != null) {
                scanButton.visibility = View.GONE
                disconnectButton.visibility = View.VISIBLE
                scanButton.isEnabled = false // Explicitly disable scan when connected

                var deviceName: String
                try {
                    deviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                            connectedDevice.name ?: getString(R.string.no_name)
                        } else {
                            getString(R.string.connection_permission_required)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        connectedDevice.name ?: getString(R.string.no_name)
                    }
                } catch (se: SecurityException) {
                    Log.e(tag, "updateMacAddressDisplay: SecurityException getting remote device name: ${se.message}")
                    deviceName = getString(R.string.security_error)
                }
                bluetoothMacAddressTextView.text = getString(R.string.connected_to_device, deviceName)
            } else {
                scanButton.visibility = View.VISIBLE
                disconnectButton.visibility = View.GONE
                if (bluetoothAdapter?.isDiscovering == false) { // Only enable scan if not currently discovering
                   scanButton.isEnabled = true
                }

                var localName: String?
                if (bluetoothAdapter?.isEnabled == true) {
                    try {
                        localName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                                bluetoothAdapter?.name
                            } else {
                                Log.w(tag, "updateMacAddressDisplay: BLUETOOTH_CONNECT permission missing for own device name.")
                                getString(R.string.connection_permission_required)
                            }
                        } else {
                            @Suppress("DEPRECATION")
                            bluetoothAdapter?.name
                        }
                        if (localName == null) {
                            localName = getString(R.string.no_name)
                        }
                    } catch (se: SecurityException) {
                        Log.e(tag, "updateMacAddressDisplay: SecurityException getting own device name: ${se.message}")
                        localName = getString(R.string.security_error)
                    }
                } else {
                    localName = getString(R.string.bluetooth_is_off)
                }
                bluetoothMacAddressTextView.text = getString(R.string.my_device, localName)
            }
        }
    }

    private inner class AcceptThread : Thread() {
        private var tempServerSocket: BluetoothServerSocket? = null // Renamed from mmServerSocket

        init {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED) {
                        tempServerSocket = bluetoothAdapter?.listenUsingRfcommWithServiceRecord(serviceName, myUuid)
                        this@MainActivity.bluetoothServerSocket = tempServerSocket // Assign to class member
                        Log.d(tag, "AcceptThread: Server socket created with service UUID $myUuid")
                    } else {
                        Log.e(tag, "AcceptThread: BLUETOOTH_CONNECT or BLUETOOTH_ADVERTISE permission missing for server socket.")
                        runOnUiThread {
                            Toast.makeText(this@MainActivity,
                                getString(R.string.insufficient_server_permissions), Toast.LENGTH_LONG).show()
                                updateMacAddressDisplay(null) // Reflect error state
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    tempServerSocket = bluetoothAdapter?.listenUsingRfcommWithServiceRecord(serviceName, myUuid)
                    this@MainActivity.bluetoothServerSocket = tempServerSocket // Assign to class member
                    Log.d(tag, "AcceptThread: Server socket created (legacy).")
                }
            } catch (e: IOException) {
                Log.e(tag, "AcceptThread: listenUsingRfcommWithServiceRecord() failed.", e)
                runOnUiThread {
                    Toast.makeText(this@MainActivity,
                        getString(R.string.failed_to_create_server_socket), Toast.LENGTH_LONG).show()
                        updateMacAddressDisplay(null) // Reflect error state
                }
            } catch (se: SecurityException) {
                Log.e(tag, "AcceptThread: SecurityException while creating server socket.", se)
                runOnUiThread {
                    Toast.makeText(this@MainActivity,
                        getString(R.string.security_error_while_creating_socket), Toast.LENGTH_LONG).show()
                         updateMacAddressDisplay(null) // Reflect error state
                    }
            }
        }
        override fun run() {
            // Use the class member bluetoothServerSocket, which should have been initialized
            val currentServerSocket = this@MainActivity.bluetoothServerSocket 
            if (currentServerSocket == null) {
                Log.e(tag, "AcceptThread: Server socket is null, cannot accept connections.")
                updateMacAddressDisplay(null) // Reflect error state
                return 
            }
            var socket: BluetoothSocket?
            try {
                Log.d(tag, "AcceptThread: Waiting for a connection...")
                while (!isInterrupted && this@MainActivity.bluetoothServerSocket != null) { // Check if server socket is still valid
                     socket = currentServerSocket.accept() // Blocking call
                     socket?.let { acceptedSocket ->
                        Log.i(tag, "AcceptThread: Connection accepted from ${acceptedSocket.remoteDevice.address}")
                        synchronized(this@MainActivity) {
                            closeClientSocket() 
                            this@MainActivity.clientSocket = acceptedSocket
                            communicationThread = CommunicationThread(acceptedSocket)
                            communicationThread?.start()
                            updateMacAddressDisplay(acceptedSocket.remoteDevice) 
                            Log.i(tag, "AcceptThread: CommunicationThread started.")
                        }
                        // Optionally close server socket if you only want one connection at a time
                        // and are not planning to immediately listen again after this one drops.
                        // For this app, we might want to keep it open or explicitly restart it after disconnect.
                        // For now, let's keep it open, or rely on startServer() to manage it.
                        // currentServerSocket.close() // Decided to manage this via startServer/closeServerSocket
                        // break // Exit loop after one connection
                    }
                }
            } catch (e: IOException) {
                if (!isInterrupted && this@MainActivity.bluetoothServerSocket != null) { 
                    Log.e(tag, "AcceptThread: accept() failed or socket was closed.", e)
                    runOnUiThread {
                        if (this@MainActivity.bluetoothServerSocket != null) { // Only show if server wasn't intentionally closed
                            Toast.makeText(this@MainActivity,
                                getString(R.string.failed_to_accept_connection),
                                Toast.LENGTH_SHORT).show()
                        }
                    }
                    updateMacAddressDisplay(null) // Connection failed, update UI
                } else {
                    Log.d(tag, "AcceptThread: Interrupted or server socket closed.")
                }
            } finally {
                Log.d(tag, "AcceptThread: Exiting run method.")
                // Server socket is managed by startServer and closeServerSocket now.
                // Do not close it here unless it's a specific local tempServerSocket.
            }
        }

        fun cancel() {
            try {
                interrupt() 
                // tempServerSocket?.close() // This was local to init, class member is bluetoothServerSocket
                this@MainActivity.bluetoothServerSocket?.close() // Close the main server socket
                this@MainActivity.bluetoothServerSocket = null // Nullify it
                Log.d(tag, "AcceptThread: Cancelled, server socket closed.")
            } catch (e: IOException) {
                Log.e(tag, "AcceptThread: Failed to close server socket when cancelled.", e)
            }
        }
    }

    private inner class ConnectThread(private val deviceToConnect: BluetoothDevice) : Thread() {
        private var mmSocket: BluetoothSocket? = null

        init {
            try {
                 if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                        mmSocket = deviceToConnect.createRfcommSocketToServiceRecord(myUuid)
                    } else {
                        Log.e(tag, "ConnectThread: BLUETOOTH_CONNECT permission missing for createRfcommSocketToServiceRecord.")
                        runOnUiThread {
                            Toast.makeText(this@MainActivity,
                                getString(R.string.connection_permission_is_missing), Toast.LENGTH_LONG).show()
                                updateMacAddressDisplay(null) // Reflect connection failure
                        }
                    }
                } else {
                     @Suppress("DEPRECATION")
                     mmSocket = deviceToConnect.createRfcommSocketToServiceRecord(myUuid)
                }
            } catch (e: IOException) {
                Log.e(tag, "ConnectThread: createRfcommSocketToServiceRecord() failed.", e)
                runOnUiThread {
                    Toast.makeText(this@MainActivity,
                        getString(R.string.failed_to_create_socket), Toast.LENGTH_LONG).show()
                         updateMacAddressDisplay(null) // Reflect connection failure
                }
            } catch (se: SecurityException) {
                Log.e(tag, "ConnectThread: SecurityException saat createRfcommSocketToServiceRecord(). Check permission.", se)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, getString(R.string.security_error_while_creating_socket),
                        Toast.LENGTH_LONG).show()
                         updateMacAddressDisplay(null) // Reflect connection failure
                }
            }
        }

        override fun run() {
            if (mmSocket == null) {
                Log.e(tag, "ConnectThread: mmSocket is null, cannot connect.")
                updateMacAddressDisplay(null) 
                return 
            }
            Log.d(tag, "ConnectThread: Start.")
            
            val deviceName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    deviceToConnect.name ?: getString(R.string.no_name)
                } else {
                    Log.w(tag, "ConnectThread: BLUETOOTH_CONNECT permission missing for device name.")
                    getString(R.string.hidden_device_no_permission)
                }
            } else {
                @Suppress("DEPRECATION")
                deviceToConnect.name ?: getString(R.string.no_name)
            }

            try {
                 if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                         bluetoothAdapter?.cancelDiscovery()
                    } else {
                        Log.w(tag, "ConnectThread: BLUETOOTH_SCAN permission missing to cancel discovery.")
                    }
                } else {
                     @Suppress("DEPRECATION") // cancelDiscovery() is fine here, permission check above handles S+
                     bluetoothAdapter?.cancelDiscovery()
                }
            } catch (se: SecurityException) { // Catch SecurityException from cancelDiscovery
                Log.e(tag, "ConnectThread: SecurityException saat cancelDiscovery.", se)
            }


            mmSocket?.let { socket ->
                try {
                    Log.i(tag, "ConnectThread: Trying to connect to $deviceName (${deviceToConnect.address})")
                    socket.connect() 
                    Log.i(tag, "ConnectThread: Connection to $deviceName successful.")
                                        
                    synchronized(this@MainActivity) {
                        closeClientSocket() 
                        this@MainActivity.clientSocket = socket
                        communicationThread = CommunicationThread(socket)
                        communicationThread?.start()
                        updateMacAddressDisplay(socket.remoteDevice) 
                        Log.i(tag, "ConnectThread: CommunicationThread started.")
                    }
                    runOnUiThread { 
                        Toast.makeText(this@MainActivity, getString(R.string.connected_to_device, deviceName),
                            Toast.LENGTH_SHORT).show()
                        alertDialog?.dismiss()
                    }

                } catch (e: IOException) {
                    Log.e(tag, "ConnectThread: Failed to connect to $deviceName.", e)
                    try {
                        socket.close()
                    } catch (closeException: IOException) {
                        Log.e(tag, "ConnectThread: Failed to close socket after connection failed.", closeException)
                    }
                    runOnUiThread {
                        Toast.makeText(this@MainActivity,
                            getString(R.string.failed_to_connect_to, deviceName), Toast.LENGTH_LONG).show()
                    }
                    // Ensure clientSocket is nullified if it was this one
                    if (this@MainActivity.clientSocket == socket) {
                         this@MainActivity.clientSocket = null
                         updateMacAddressDisplay(null) 
                    }
                } catch (se: SecurityException) {
                     Log.e(tag, "ConnectThread: SecurityException during connect().", se)
                     runOnUiThread { Toast.makeText(this@MainActivity,
                         getString(R.string.security_error_while_connecting), Toast.LENGTH_LONG).show() }
                     try {
                         socket.close()
                     } catch (e: IOException) {
                         Log.e(tag, "ConnectThread: Failed to close socket after security exception.", e)
                     }
                    if (this@MainActivity.clientSocket == socket) {
                         this@MainActivity.clientSocket = null
                         updateMacAddressDisplay(null) 
                    }
                }
            }
        }

        fun cancel() {
            try {
                interrupt() 
                mmSocket?.close()
                Log.d(tag, "ConnectThread: Cancelled, socket closed.")
            } catch (e: IOException) {
                Log.e(tag, "ConnectThread: Failed to close socket when cancelled.", e)
            }
        }
    }

     private inner class CommunicationThread(private val connectedSocket: BluetoothSocket) : Thread() {
        private val inputStream: InputStream?
        private val outputStream: OutputStream?

        init {
            var tempIn: InputStream? = null
            var tempOut: OutputStream? = null
            try {
                tempIn = connectedSocket.inputStream
                tempOut = connectedSocket.outputStream
            } catch (e: IOException) {
                Log.e(tag, "CommunicationThread: Failed to get streams.", e)
            }
            inputStream = tempIn
            outputStream = tempOut
            Log.d(tag, "CommunicationThread: Streams obtained.")
        }

        override fun run() {
            if (inputStream == null) {
                Log.e(tag, "CommunicationThread: InputStream null, can not read.")
                 this@MainActivity.closeClientSocket() // Close if streams are not available
                return
            }
            val buffer = ByteArray(1024)
            var numBytes: Int

            Log.d(tag, "CommunicationThread: Start listening to messages.")
            while (!isInterrupted && connectedSocket.isConnected) { // Added connectedSocket.isConnected
                try {
                    numBytes = inputStream.read(buffer)
                    if (numBytes > 0) {
                        val receivedMessage = String(buffer, 0, numBytes)
                        Log.d(tag, "CommunicationThread: Message received: $receivedMessage")
                        runOnUiThread {
                            val chatMessage = ChatMessage(receivedMessage, false)
                            chatAdapter.addMessage(chatMessage)
                            chatRecyclerView.scrollToPosition(chatAdapter.itemCount - 1)
                            // Toast.makeText(this@MainActivity,
                            //    getString(R.string.message_received), Toast.LENGTH_SHORT).show() // Can be noisy
                        }
                    } else if (numBytes == -1) {
                        Log.d(tag, "CommunicationThread: End of stream. Connection closed by remote.")
                        this@MainActivity.closeClientSocket() 
                        break
                    }
                } catch (e: IOException) {
                    if (!isInterrupted) {
                        Log.e(tag, "CommunicationThread: Failed to read from InputStream or connection lost.", e)
                        runOnUiThread {
                            // Only show toast if socket was previously connected and not intentionally closed
                            if (this@MainActivity.clientSocket == connectedSocket) {
                                Toast.makeText(this@MainActivity,
                                    getString(R.string.connection_lost), Toast.LENGTH_LONG).show()
                            }
                        }
                        this@MainActivity.closeClientSocket() 
                    }
                    break 
                }
            }
            Log.d(tag, "CommunicationThread: Finished")
        }

        fun write(bytes: ByteArray) {
            if (outputStream == null || !connectedSocket.isConnected) { // Added !connectedSocket.isConnected
                Log.e(tag, "CommunicationThread: OutputStream null or socket not connected, unable to write.")
                runOnUiThread {
                    Toast.makeText(this@MainActivity,
                        getString(R.string.unable_to_send), Toast.LENGTH_SHORT).show()
                }
                // Optionally close client socket if trying to write to a dead connection
                if (!connectedSocket.isConnected) this@MainActivity.closeClientSocket()
                return
            }
            try {
                outputStream.write(bytes)
                Log.d(tag, "CommunicationThread: Message sent: ${String(bytes)}")
            } catch (e: IOException) {
                Log.e(tag, "CommunicationThread: Failed to write to OutputStream.", e)
                runOnUiThread {
                    Toast.makeText(this@MainActivity,
                        getString(R.string.failed_to_send_message), Toast.LENGTH_LONG).show()
                }
                 this@MainActivity.closeClientSocket() 
            }
        }

        fun cancel() {
            try {
                interrupt()
                inputStream?.close()
                outputStream?.close()
                if (connectedSocket.isConnected) { // Only close if connected
                    connectedSocket.close()
                }
                Log.d(tag, "CommunicationThread: Cancelled, streams and socket closed.")
            } catch (e: IOException) {
                Log.e(tag, "CommunicationThread: Failed to close resources on cancel.", e)
            }
        }
    }


    private fun closeClientSocket() {
        Log.d(tag, "closeClientSocket: Close the client socket and communication thread.")
        communicationThread?.cancel()
        communicationThread = null
        try {
            clientSocket?.close()
        } catch (e: IOException) {
            Log.e(tag, "closeClientSocket: Failed to close client socket.", e)
        }
        clientSocket = null
        updateMacAddressDisplay(null) // Update UI to reflect disconnection
    }

    private fun closeServerSocket() {
        Log.d(tag, "closeServerSocket: Close the server socket.")
        acceptThread?.cancel() // Ensure the accept thread is stopped before closing its socket
        acceptThread = null
        // The bluetoothServerSocket is closed within AcceptThread.cancel(), 
        // but as a safeguard or if AcceptThread wasn't running:
        if (bluetoothServerSocket != null) {
            try {
                bluetoothServerSocket?.close()
            } catch (e: IOException) {
                Log.e(tag, "closeServerSocket: Failed to close server socket.", e)
            }
            bluetoothServerSocket = null
        }
         updateMacAddressDisplay(null) // Reflect that server is no longer listening (or ready to listen)
    }


    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(discoveryReceiver)
        
        // Cancel discovery with permission check
        if (bluetoothAdapter?.isDiscovering == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    bluetoothAdapter?.cancelDiscovery()
                }
            } else {
                 bluetoothAdapter?.cancelDiscovery()
            }
        }

        // Cancel threads
        acceptThread?.cancel()
        connectThread?.cancel()
        communicationThread?.cancel() 

        // Close sockets
        closeClientSocket()
        closeServerSocket()
        
        alertDialog?.dismiss() 
        Log.d(tag, "onDestroy: All resources cleared.")
    }
}
