package com.rexxal.phonedetector

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.security.MessageDigest

/**
 * Pairs the two phones over Bluetooth/Wi-Fi (Google Nearby Connections, no server).
 * The secret code is hashed into the service ID, so only phones with the same code find each other.
 */
class Link(
    ctx: Context,
    code: String,
    private val hidden: Boolean,
    private val onState: (String) -> Unit,
    private val onMessage: (String) -> Unit,
) {
    private val client = Nearby.getConnectionsClient(ctx)
    private val serviceId = "com.rexxal.phonedetector." + sha(code)
    private var endpoint: String? = null
    private val strategy = Strategy.P2P_POINT_TO_POINT

    val connected get() = endpoint != null

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            p.asBytes()?.let { onMessage(String(it)) }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {}
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            client.acceptConnection(id, payloads)
        }
        override fun onConnectionResult(id: String, r: ConnectionResolution) {
            if (r.status.isSuccess) {
                endpoint = id
                client.stopDiscovery(); client.stopAdvertising()
                onState("Connected")
            } else onState("Connection failed, retrying…").also { start() }
        }
        override fun onDisconnected(id: String) {
            endpoint = null
            onState("Disconnected, searching…")
            start()
        }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            onState("Found hidden phone, connecting…")
            client.requestConnection("finder", id, lifecycle)
        }
        override fun onEndpointLost(id: String) {}
    }

    fun start() {
        if (hidden) {
            client.startAdvertising("hidden", serviceId, lifecycle,
                AdvertisingOptions.Builder().setStrategy(strategy).build())
                .addOnSuccessListener { onState("Waiting for finder…") }
                .addOnFailureListener { onState("Advertise error: ${it.message}") }
        } else {
            client.startDiscovery(serviceId, discovery,
                DiscoveryOptions.Builder().setStrategy(strategy).build())
                .addOnSuccessListener { onState("Searching for hidden phone…") }
                .addOnFailureListener { onState("Discovery error: ${it.message}") }
        }
    }

    fun send(msg: String) {
        endpoint?.let { client.sendPayload(it, Payload.fromBytes(msg.toByteArray())) }
    }

    fun stop() = client.stopAllEndpoints().also {
        client.stopAdvertising(); client.stopDiscovery()
    }

    private fun sha(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.trim().toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
}
