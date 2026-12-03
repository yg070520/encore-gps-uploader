package com.example.cartracker

import android.content.Context
import android.os.SystemClock
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Maintains one MQTT connection for the lifetime of the application process.
 * GPS messages are published with QoS 1 while the connection is available.
 */
object MqttPublisher {
    private val brokerUri = BuildConfig.MQTT_BROKER_URI
    private val mqttUser = BuildConfig.MQTT_USERNAME
    private val mqttPass = BuildConfig.MQTT_PASSWORD
    private val clientId = BuildConfig.MQTT_CLIENT_ID
    private val statusTopic = BuildConfig.MQTT_STATUS_TOPIC

    private const val CONNECT_TIMEOUT_MS = 15_000L
    private const val INITIAL_RETRY_MS = 5_000L
    private const val RECONNECT_DELAY_MS = 5_000L
    private const val PUBLISH_ERROR_LOG_INTERVAL_MS = 30_000L

    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "cartracker-mqtt").apply { isDaemon = true }
    }
    private val connecting = AtomicBoolean(false)
    private val reconnectScheduled = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var client: MqttAsyncClient? = null

    @Volatile
    private var lastPublishErrorAt = 0L

    @Synchronized
    fun start(context: Context) {
        appContext = context.applicationContext
        if (client == null) {
            try {
                client = MqttAsyncClient(
                    brokerUri,
                    clientId,
                    MemoryPersistence()
                ).also { newClient ->
                    newClient.setCallback(callback)
                }
                log("MQTT_INIT", "$brokerUri topic=$statusTopic clientId=$clientId")
            } catch (e: Exception) {
                log("MQTT_INIT_FAIL", e.toString())
            }
        }
        scheduleConnect(0L)
    }

    fun publish(context: Context, payload: String) = publishTo(context, statusTopic, payload)

    fun publishTo(context: Context, topic: String, payload: String) {
        start(context)
        scheduler.execute {
            val current = client ?: return@execute
            if (!current.isConnected) {
                scheduleConnect(0L)
                return@execute
            }

            try {
                current.publish(
                    topic,
                    payload.toByteArray(Charsets.UTF_8),
                    1,
                    false
                )
            } catch (e: Exception) {
                logPublishError(e)
                scheduleConnect(0L)
            }
        }
    }

    private val callback = object : MqttCallbackExtended {
        override fun connectComplete(reconnect: Boolean, serverURI: String?) {
            log("MQTT_CONNECTED", "server=$serverURI reconnect=$reconnect")
        }

        override fun connectionLost(cause: Throwable?) {
            log("MQTT_LOST", cause?.toString() ?: "unknown")
            scheduleConnect(RECONNECT_DELAY_MS)
        }

        override fun messageArrived(topic: String?, message: MqttMessage?) = Unit

        override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
    }

    private fun scheduleConnect(delayMs: Long) {
        val current = client ?: return
        if (current.isConnected || !reconnectScheduled.compareAndSet(false, true)) return

        scheduler.schedule({
            reconnectScheduled.set(false)
            connect()
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun connect() {
        val current = client ?: return
        if (current.isConnected || !connecting.compareAndSet(false, true)) return

        scheduler.execute {
            try {
                current.connect(connectOptions()).waitForCompletion(CONNECT_TIMEOUT_MS)
            } catch (e: Exception) {
                log("MQTT_CONNECT_FAIL", e.toString())
                scheduleConnect(INITIAL_RETRY_MS)
            } finally {
                connecting.set(false)
                if (!current.isConnected) {
                    scheduleConnect(INITIAL_RETRY_MS)
                }
            }
        }
    }

    private fun connectOptions() = MqttConnectOptions().apply {
        isAutomaticReconnect = false
        isCleanSession = true
        userName = mqttUser
        password = mqttPass.toCharArray()
        keepAliveInterval = 30
        connectionTimeout = 10
        maxInflight = 10
        mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
    }

    private fun logPublishError(error: Exception) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPublishErrorAt >= PUBLISH_ERROR_LOG_INTERVAL_MS) {
            lastPublishErrorAt = now
            log("MQTT_PUBLISH_FAIL", error.toString())
        }
    }

    private fun log(tag: String, message: String) {
        appContext?.let { Logger.event(it, tag, message) }
    }
}
