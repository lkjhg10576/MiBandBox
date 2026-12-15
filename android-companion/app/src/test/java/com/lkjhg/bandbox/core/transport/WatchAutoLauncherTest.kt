package com.lkjhg.bandbox.core.transport

import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WatchAutoLauncher] 纯 JVM 单测：验证「伴侣 App 打开时唤醒并打开手环端 BandBox 从手机传输页」的生命周期契约。
 */
class WatchAutoLauncherTest {

    private class FakeSettings(initialAutoLaunch: Boolean = true) : SettingsStore {
        private val _keepAlive = MutableStateFlow(false)
        private val _transportMode = MutableStateFlow(WearCompanionClient.MODE_MOCK)
        private val _autoLaunch = MutableStateFlow(initialAutoLaunch)

        override val keepAlive: StateFlow<Boolean> = _keepAlive.asStateFlow()
        override val transportMode: StateFlow<String> = _transportMode.asStateFlow()
        override val autoLaunchWatch: StateFlow<Boolean> = _autoLaunch.asStateFlow()

        override fun setKeepAlive(value: Boolean) {
            _keepAlive.value = value
        }

        override fun setTransportMode(mode: String) {
            _transportMode.value = mode
        }

        override fun setAutoLaunchWatch(value: Boolean) {
            _autoLaunch.value = value
        }
    }

    private class FakeClient(
        initialConnection: ConnectionState = ConnectionState.DISCONNECTED,
    ) : CompanionClient {
        override val connection = MutableStateFlow(initialConnection)
        override val device = MutableStateFlow<ConnectedDevice?>(null)
        override val stats = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 8)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()
        override val heartbeat = MutableStateFlow(HeartbeatSnapshot())
        override val failureReason = MutableStateFlow<String?>(null)
        override val reconnectAttempt = MutableStateFlow(0)
        override val reconnectExhausted = MutableStateFlow(false)

        val launchedUris = mutableListOf<String>()

        override suspend fun send(app: String, json: String): SendResult = SendResult(ok = true)
        override suspend fun probeLink(timeoutMillis: Long): Boolean = true
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean =
            connection.value == ConnectionState.CONNECTED

        override suspend fun launchWatchApp(uri: String): SendResult {
            synchronized(launchedUris) {
                launchedUris += uri
            }
            return SendResult(ok = true)
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit

        suspend fun awaitLaunchCount(expected: Int) {
            withTimeout(2_000) {
                while (synchronized(launchedUris) { launchedUris.size } < expected) {
                    delay(10L)
                }
            }
        }
    }

    @Test
    fun launchesImmediatelyWhenAlreadyConnectedOnOpen() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            client.awaitLaunchCount(1)

            assertEquals(listOf("/pages/set/transfer"), client.launchedUris)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coldStartWaitsForConnectedThenLaunchesOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTING)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            delay(50L)
            assertTrue(client.launchedUris.isEmpty())

            client.connection.value = ConnectionState.CONNECTED
            client.awaitLaunchCount(1)
            assertEquals(listOf("/pages/set/transfer"), client.launchedUris)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundBeforeConnectedCancelsPendingLaunch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTING)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            delay(30L)
            launcher.onAppBackgrounded()
            client.connection.value = ConnectionState.CONNECTED
            delay(80L)

            assertTrue(client.launchedUris.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun configChangeWithoutBackgroundDoesNotDoubleLaunch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            client.awaitLaunchCount(1)

            // 模拟屏幕旋转重建：只再次触发 onStart（onAppForegrounded），未经过 onAppBackgrounded。
            launcher.onAppForegrounded()
            delay(80L)

            assertEquals(1, client.launchedUris.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun warmReopenLaunchesAgain() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            client.awaitLaunchCount(1)

            launcher.onAppBackgrounded()
            launcher.onAppForegrounded()
            client.awaitLaunchCount(2)

            assertEquals(2, client.launchedUris.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reconnectWithinSameSessionDoesNotRelaunch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, FakeSettings(true), scope)

            launcher.onAppForegrounded()
            client.awaitLaunchCount(1)

            client.connection.value = ConnectionState.DISCONNECTED
            delay(20L)
            client.connection.value = ConnectionState.CONNECTED
            delay(80L)

            assertEquals(1, client.launchedUris.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun disabledSettingPreventsLaunchAndCancelsPendingWaiter() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val settings = FakeSettings(false)
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, settings, scope)

            launcher.onAppForegrounded()
            delay(60L)
            assertTrue(client.launchedUris.isEmpty())

            launcher.onAppBackgrounded()
            settings.setAutoLaunchWatch(true)
            client.connection.value = ConnectionState.CONNECTING
            launcher.onAppForegrounded()
            delay(30L)
            settings.setAutoLaunchWatch(false)
            launcher.onAutoLaunchSettingChanged(false)
            client.connection.value = ConnectionState.CONNECTED
            delay(80L)

            assertTrue(client.launchedUris.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun launchNowTriggersManualWatchLaunchEvenWhenAutoLaunchOff() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient(ConnectionState.CONNECTED)
            val launcher = WatchAutoLauncher(client, FakeSettings(false), scope)

            val result = launcher.launchNow()
            assertTrue(result.ok)
            assertEquals(listOf("/pages/set/transfer"), client.launchedUris)
        } finally {
            scope.cancel()
        }
    }
}
