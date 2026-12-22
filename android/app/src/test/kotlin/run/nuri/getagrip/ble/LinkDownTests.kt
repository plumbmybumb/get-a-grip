// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import no.nordicsemi.android.ble.observer.ConnectionObserver
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothManager
import run.nuri.getagrip.engine.FrezDynoCodec
import run.nuri.getagrip.engine.GaugeKind
import run.nuri.getagrip.engine.ProgressorGATT
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/// **What a link that goes down is called.** Both connected clients run whole here, over
/// Nordic's own `BleManager` and a scripted GATT, so what is pinned is the words a phone
/// shows for each status its Bluetooth stack can answer with, not a table of our own.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkDownTests {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val bluetooth = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Before fun radioOn() { shadowOf(bluetooth.adapter).setEnabled(true) }

    @After fun tearDown() { scope.cancel() }

    /// One client and its own gauge. The system already holds that gauge's link on a first
    /// Connect, so no scan is needed to find it.
    private inner class Rig(private val name: String, private val service: BluetoothGattService,
                            val client: ProgressorClient) {
        private val device: BluetoothDevice =
            bluetooth.adapter.getRemoteDevice("AA:BB:CC:00:00:%02X".format(++gauges))
        private val states = mutableListOf<ProgressorConnectionState>()

        init { client.onStateChange = { states += it } }

        fun attempt() {
            shadowOf(device).setName(name)
            shadowOf(bluetooth).addDevice(BluetoothProfile.GATT, BluetoothProfile.STATE_CONNECTED, device)
            client.connect()
            ShadowBluetoothManager.reset()
            settle()
            assertEquals(ProgressorConnectionState.Connecting, client.state)
        }

        /// The stack brings the link up and every step after it succeeds.
        fun comeUp() {
            val gatt = shadowOf(shadowOf(device).bluetoothGatts.last())
            gatt.addDiscoverableService(service)
            service.characteristics.forEach { gatt.allowCharacteristicNotification(it) }
            report(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            // Nordic waits before discovering services on a timer of its own, in real time.
            val patience = System.nanoTime() + 5_000_000_000
            while (!client.state.isConnected && System.nanoTime() < patience) {
                Thread.sleep(5)
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals(ProgressorConnectionState.Connected, client.state)
            states.clear()
        }

        /// The stack reports the link down with `status`, from whatever it was doing.
        fun goDown(status: Int) {
            report(status, BluetoothProfile.STATE_DISCONNECTED)
            settle()
        }

        /// To the newest client only: the stack says nothing more to one that was closed.
        private fun report(status: Int, newState: Int) {
            val gatt = shadowOf(device).bluetoothGatts.last()
            shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, status, newState)
        }

        /// The words published since the last time this was asked, in order.
        fun words(): List<String> =
            states.filterIsInstance<ProgressorConnectionState.Disconnected>().map { it.label }.also { states.clear() }
    }

    private var gauges = 0

    /// Less than the clients' one-second backoff, so a failed try is read before the next goes out.
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))

    private fun service(uuid: String, vararg characteristics: Pair<String, Int>) =
        BluetoothGattService(UUID.fromString(uuid), BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            characteristics.forEach { (id, properties) ->
                addCharacteristic(
                    BluetoothGattCharacteristic(UUID.fromString(id), properties,
                        BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE)
                        .apply {
                            addDescriptor(BluetoothGattDescriptor(cccd, BluetoothGattDescriptor.PERMISSION_WRITE))
                        },
                )
            }
        }

    private fun progressor() = Rig(
        "Progressor_1",
        service(ProgressorGATT.serviceUUID,
            ProgressorGATT.dataCharacteristicUUID to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            ProgressorGATT.controlPointCharacteristicUUID to BluetoothGattCharacteristic.PROPERTY_WRITE),
        LiveProgressorClient(context, scope),
    )

    private fun dyno(): Rig {
        val profile = FrezDynoCodec.profile
        return Rig(FrezDynoCodec.advertisedNamePrefix + "000123",
            service(profile.serviceUUID,
                profile.notifyCharacteristicUUID to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                profile.writeCharacteristicUUID!! to BluetoothGattCharacteristic.PROPERTY_WRITE),
            GattGaugeClient(context, scope, GaugeKind.frezdyno, profile))
    }

    private fun bothClients() = listOf("Progressor" to progressor(), "Frez Dyno" to dyno())

    /// The statuses a real loss arrives with: a supervision timeout, the gauge hanging up,
    /// this phone's own stack letting go, the catch-all 133, and a clean 0 nobody asked for.
    private val lossStatuses = listOf(8, 19, 22, 133, 0)

    @Test fun aGaugeLostAfterItWasUpSaysSoWhateverTheReason() {
        for (status in lossStatuses) {
            for ((name, rig) in bothClients()) {
                rig.attempt()
                rig.comeUp()
                rig.goDown(status)
                assertEquals(listOf("Lost the gauge"), rig.words(), "$name, status $status")
                assertEquals(ProgressorConnectionState.Connecting, rig.client.state, "$name waits for it to come back")
                rig.client.disconnect()
            }
        }
    }

    /// "Couldn't connect" is for a link that never came up — including one that got as far
    /// as the radio and dropped before the gauge could be read.
    @Test fun aGaugeThatNeverCameUpCouldNotBeConnected() {
        for ((name, rig) in bothClients()) {
            rig.attempt()
            rig.goDown(133)
            assertEquals(listOf("Couldn't connect"), rig.words(), name)
            rig.client.disconnect()
        }
    }

    /// The tries to get a lost gauge back fail as the same loss, and a fresh Connect after
    /// letting it go is a new link that can fail on its own terms.
    @Test fun aFailedReturnIsStillTheLossUntilTheNextConnect() {
        for ((name, rig) in bothClients()) {
            rig.attempt()
            rig.comeUp()
            rig.goDown(8)
            rig.words()
            // Waiting for a gauge to come back is Nordic's `autoConnect`: it keeps the first
            // refusal to itself and hands the wait to the system, which reports the next.
            rig.goDown(133)
            assertEquals(emptyList(), rig.words(), "$name is still waiting")
            rig.goDown(133)
            assertEquals(listOf("Lost the gauge"), rig.words(), "$name, a try to get it back")
            rig.client.disconnect()
            assertEquals(listOf("Disconnected"), rig.words(), "$name, let go on purpose")
            rig.attempt()
            rig.goDown(133)
            assertEquals(listOf("Couldn't connect"), rig.words(), "$name, a new Connect")
            rig.client.disconnect()
        }
    }

    /// A drop we asked for is not a loss.
    @Test fun lettingTheGaugeGoOnPurposeIsNotALoss() {
        for ((name, rig) in bothClients()) {
            rig.attempt()
            rig.comeUp()
            rig.client.disconnect()
            rig.goDown(0)
            assertEquals(listOf("Disconnected"), rig.words(), name)
            assertFalse(rig.client.state.isBusy, "$name stays down")
        }
    }

    /// The codes keep their own words while the link has never been up.
    @Test fun theReasonCodesOnlySpeakBeforeTheLinkIsUp() {
        val every = listOf(ConnectionObserver.REASON_UNKNOWN, ConnectionObserver.REASON_SUCCESS,
            ConnectionObserver.REASON_TERMINATE_LOCAL_HOST, ConnectionObserver.REASON_TERMINATE_PEER_USER,
            ConnectionObserver.REASON_LINK_LOSS, ConnectionObserver.REASON_NOT_SUPPORTED,
            ConnectionObserver.REASON_CANCELLED, ConnectionObserver.REASON_TIMEOUT)
        for (reason in every) {
            assertEquals("Lost the gauge", linkDownText(reason, wasUp = true, notSupported = "Not a Progressor"))
        }
        fun neverUp(reason: Int) = linkDownText(reason, wasUp = false, notSupported = "Not a Progressor")
        assertEquals("Connection timed out", neverUp(ConnectionObserver.REASON_TIMEOUT))
        assertEquals("Not a Progressor", neverUp(ConnectionObserver.REASON_NOT_SUPPORTED))
        assertEquals("Couldn't connect", neverUp(ConnectionObserver.REASON_TERMINATE_PEER_USER))
        assertEquals("Couldn't connect", neverUp(ConnectionObserver.REASON_UNKNOWN))
    }

    private companion object {
        val cccd: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
