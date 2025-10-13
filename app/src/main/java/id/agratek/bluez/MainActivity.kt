package id.agratek.bluez

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import id.agratek.bluez.tools.BluetoothHelper
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var chatRecyclerView: RecyclerView
    private lateinit var messageEditText: EditText
    private lateinit var sendButton: Button
    private lateinit var scanButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var deviceTextView: TextView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var bluetoothHelper: BluetoothHelper
    private lateinit var progressCircular: ProgressBar
    private lateinit var inputAreaLayout: LinearLayout
    private val tag = "MainActivityBluez"
    private var myName = ""

    fun setMyName() {
        deviceTextView.text = getString(R.string.my_device, myName)
    }

    fun onDisconnected() {
        runOnUiThread {
            scanButton.visibility = View.VISIBLE
            disconnectButton.visibility = View.GONE
            inputAreaLayout.visibility = View.GONE
            setMyName()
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
        disconnectButton = findViewById(R.id.disconnect_button)
        deviceTextView = findViewById(R.id.device_textview)
        progressCircular = findViewById(R.id.progressCircular)
        inputAreaLayout = findViewById(R.id.inputAreaLayout)

        chatRecyclerView.layoutManager = LinearLayoutManager(this)
        chatAdapter = ChatAdapter(mutableListOf())
        chatRecyclerView.adapter = chatAdapter

        inputAreaLayout.visibility = View.GONE

        bluetoothHelper = BluetoothHelper(this)
        bluetoothHelper.start()
        bluetoothHelper.setOnDiscoverable { deviceName ->
            myName = deviceName
            setMyName()
        }
        bluetoothHelper.setOnDiscoveryStarted {
            scanButton.isEnabled = false
            progressCircular.visibility = View.VISIBLE
            deviceTextView.text = getString(R.string.scan_device)
        }
        bluetoothHelper.setOnDiscoveryFinished {
            progressCircular.visibility = View.GONE
            scanButton.isEnabled = true
            setMyName()
        }
        bluetoothHelper.setOnConnected { device ->
//            Log.d(tag, "Connected with ${bluetoothHelper.getDeviceName(device)}")
            runOnUiThread {
                scanButton.visibility = View.GONE
                disconnectButton.visibility = View.VISIBLE
                inputAreaLayout.visibility = View.VISIBLE
                deviceTextView.text = getString(
                    R.string.connected_to_device, bluetoothHelper.getDeviceName(device))
            }
        }
        bluetoothHelper.setOnDisconnected {
            onDisconnected()
            bluetoothHelper.start()
        }
        bluetoothHelper.setOnReceiveMessage { message ->
            Log.d(tag, "Received message: $message")
            runOnUiThread {
                val chatMessage = ChatMessage(message, false)
                chatAdapter.addMessage(chatMessage)
                chatRecyclerView.scrollToPosition(chatAdapter.itemCount - 1)
            }
        }

        sendButton.setOnClickListener {
            val message = messageEditText.text.toString()
            if (message.isNotEmpty()) {
                messageEditText.setText("")
                val chatMessage = ChatMessage(message, true)
                chatAdapter.addMessage(chatMessage)
                chatRecyclerView.scrollToPosition(chatAdapter.itemCount - 1)
                bluetoothHelper.write(message.toByteArray())
            }
        }

        scanButton.setOnClickListener {
            bluetoothHelper.startDiscovery()
        }
        
        disconnectButton.setOnClickListener {
            bluetoothHelper.close()
            onDisconnected()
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
    }

    override fun onDestroy() {
        super.onDestroy()
        bluetoothHelper.release()
    }
}
