Bluez
=====

This is a simple chat application that uses Bluetooth. It doesn't require the internet.

The goal is to understand how it works as a preparation for other things like data syncing.

It was created in Android Studio with the help of Gemini.

It uses English by default. Additionally, Indonesian is automatically activated according to your phone's settings.

The name Bluez is taken from the name of the Debian package that manages Bluetooth.

.. image:: chat.png


Bluetooth Helper
----------------

Bluetooth handling is done by the ``BluetoothHelper`` class to make it easier to
implement in other applications. Here's how to use it.

In ``Activity`` make the declaration::

    private lateinit var bluetoothHelper: BluetoothHelper

Then in ``onCreate()`` create the instance::

    override fun onCreate( ... ) {

        ...

        bluetoothHelper = BluetoothHelper(this)

        ...
    }

In ``onDestroy()`` do cleanup::

    override fun onDestroy() {
        super.onDestroy()
        bluetoothHelper.release()
    }

To start a Bluetooth session **as a server** run::

    bluetoothHelper.start()

When **as a client** run::

    bluetoothHelper.start(false)

When **as a server** get your own name by::

    bluetoothHelper.setOnDiscoverable { deviceName ->
        Log.d(tag, "My name is $deviceName")
        ...
    }

When **as a client** looking for servers::

    bluetooth.Helper.setOnDiscoveryStarted {
        progressCircular.visibility = View.VISIBLE
        ...
    }

When the search ends::

    bluetoothHelper.setOnDiscoveryFinished {
        progressCircular.visibility = View.GONE
        ...
    }

When the device is connected::

    bluetoothHelper.setOnConnected { device ->
        Log.d(tag, "Connected with ${bluetoothHelper.getDeviceName(device)}")
        ...
    }

When disconnected::

    bluetoothHelper.setOnDisconnected {
        ...
    }
    

When receiving a message::

    bluetoothHelper.setOnReceiveMessage{ message ->
        Log.d(tag, "Received message: $message")
        ...
    }
