package com.simplecoil.simplecoil;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.os.Handler;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.lifecycle.Lifecycle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Exercises real activity callbacks without starting a scan or connecting to a blaster. */
@RunWith(AndroidJUnit4.class)
public class BluetoothLifecycleRegressionTest {
    private static final String ADDRESS = "00:11:22:33:44:55";
    private ActivityScenario<FullscreenActivity> scenario;
    private FullscreenActivity activity;
    private RecordingBluetoothService bluetooth;
    private SharedPreferences preferences;
    private String savedDeviceAddress;
    private boolean hadDeviceAddress;
    private boolean savedBossMode;
    private byte savedPlayerID;

    @Before
    public void setUp() {
        savedBossMode = Globals.getInstance().mBossMode;
        savedPlayerID = Globals.getInstance().mPlayerID;
        Globals.getInstance().mBossMode = false;
        Globals.getInstance().mGameState = Globals.GAME_STATE_NONE;
        Globals.getInstance().mUseGPS = false;
        scenario = ActivityScenario.launch(FullscreenActivity.class);
        scenario.onActivity(current -> {
            activity = current;
            preferences = current.getSharedPreferences(FullscreenActivity.PREF_NAME, 0);
            hadDeviceAddress = preferences.contains(FullscreenActivity.PREF_DEVICE_ADDRESS);
            savedDeviceAddress = preferences.getString(FullscreenActivity.PREF_DEVICE_ADDRESS, null);
            bluetooth = new RecordingBluetoothService();
            set("mBluetoothLeService", bluetooth);
            set("mBluetoothLeScanner", null);
            set("mBLEServiceConnection", null);
            set("mBLEServiceBound", false);
            set("mDeviceAddress", ADDRESS);
            set("mUseNetwork", false);
            set("mScanning", false);
            set("mConnected", true);
            set("mCommunicating", true);
            status().setText("unchanged");
        });
    }

    @After
    public void tearDown() {
        try {
            if (scenario != null) {
                scenario.onActivity(current -> {
                    // No test binding was registered with Android.
                    set("mBLEServiceBound", false);
                    invoke("stopBLEScan");
                });
                scenario.close();
            }
        } finally {
            // A successful fake binding saves its address. Restore it even
            // if activity cleanup failed, before the next launch can retry it.
            if (preferences != null) {
                SharedPreferences.Editor editor = preferences.edit();
                if (hadDeviceAddress) editor.putString(FullscreenActivity.PREF_DEVICE_ADDRESS, savedDeviceAddress);
                else editor.remove(FullscreenActivity.PREF_DEVICE_ADDRESS);
                editor.commit();
            }
            Globals.getInstance().mBossMode = savedBossMode;
            Globals.getInstance().mPlayerID = savedPlayerID;
        }
    }

    @Test
    public void missedPrimaryServiceDiscoveryRestoresSetupWithoutConnectingAgain() {
        scenario.onActivity(current -> {
            BluetoothGattService recoil = recoilService();
            bluetooth.connected = true;
            bluetooth.services = Collections.singletonList(recoil);
            set("mGattReceiverRegistered", true);
            set("mTelemetryCharacteristic", null);
            set("mCommandCharacteristic", null);
            set("mConnected", false);

            invoke("restoreMissedGattSetup");

            assertTrue((boolean) get("mConnected"));
            assertFalse((boolean) get("mCommunicating"));
            assertSame(recoil.getCharacteristic(BluetoothLeService.UUID_RECOIL_TELEMETRY),
                    get("mTelemetryCharacteristic"));
            assertSame(recoil.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_COMMAND_UUID)),
                    get("mCommandCharacteristic"));
            assertEquals(1, bluetooth.notifications);
            assertEquals(1, bluetooth.reads);
            assertEquals(0, bluetooth.connections);
            assertEquals(0, bluetooth.writes);
        });
    }

    @Test
    public void missedSecondaryServiceDiscoveryRestoresOnlyTheBossSecondGun() {
        scenario.onActivity(current -> {
            Globals.getInstance().mBossMode = true;
            Globals.getInstance().mPlayerID = Globals.BOSS_PLAYER_ID;
            Globals.getInstance().mGameState = Globals.GAME_STATE_RUNNING;
            BluetoothGattService recoil = recoilService();
            RecordingBluetoothService secondary = new RecordingBluetoothService();
            secondary.connected = true;
            secondary.services = Collections.singletonList(recoil);
            set("mSecondaryBluetoothLeService", secondary);
            set("mSecondaryBLEServiceBound", false);
            set("mGattReceiverRegistered", true);
            set("mSecondaryTelemetryCharacteristic", null);
            set("mSecondaryCommandCharacteristic", null);
            set("mSecondaryConnected", false);

            invoke("restoreMissedGattSetup");

            assertTrue((boolean) get("mSecondaryConnected"));
            assertFalse((boolean) get("mSecondaryCommunicating"));
            assertSame(recoil.getCharacteristic(BluetoothLeService.UUID_RECOIL_TELEMETRY),
                    get("mSecondaryTelemetryCharacteristic"));
            assertSame(recoil.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_COMMAND_UUID)),
                    get("mSecondaryCommandCharacteristic"));
            assertEquals(1, secondary.notifications);
            assertEquals(1, secondary.reads);
            assertEquals(1, secondary.writes);
            assertEquals(0, secondary.connections);
            assertEquals(0, bluetooth.notifications);
            assertEquals(0, bluetooth.writes);
        });
    }

    @Test
    public void alreadyInitializedBothGunsDoNotRepeatSetupOrReload() {
        scenario.onActivity(current -> {
            Globals.getInstance().mBossMode = true;
            Globals.getInstance().mPlayerID = Globals.BOSS_PLAYER_ID;
            Globals.getInstance().mGameState = Globals.GAME_STATE_RUNNING;
            BluetoothGattService recoil = recoilService();
            RecordingBluetoothService secondary = new RecordingBluetoothService();
            bluetooth.connected = secondary.connected = true;
            bluetooth.services = secondary.services = Collections.singletonList(recoil);
            set("mSecondaryBluetoothLeService", secondary);
            set("mSecondaryBLEServiceBound", false);
            set("mGattReceiverRegistered", true);
            set("mTelemetryCharacteristic", recoil.getCharacteristic(BluetoothLeService.UUID_RECOIL_TELEMETRY));
            set("mSecondaryTelemetryCharacteristic", recoil.getCharacteristic(BluetoothLeService.UUID_RECOIL_TELEMETRY));
            set("mSecondaryCommunicating", true);

            invoke("restoreMissedGattSetup");
            invoke("restoreMissedGattSetup");

            assertTrue((boolean) get("mCommunicating"));
            assertTrue((boolean) get("mSecondaryCommunicating"));
            assertEquals(0, bluetooth.notifications + secondary.notifications);
            assertEquals(0, bluetooth.reads + secondary.reads);
            assertEquals(0, bluetooth.writes + secondary.writes);
            assertEquals(0, bluetooth.connections + secondary.connections);
        });
    }

    private static BluetoothGattService recoilService() {
        BluetoothGattService recoil = new BluetoothGattService(
                UUID.fromString(GattAttributes.RECOIL_MAIN_SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY);
        for (String uuid : new String[] {GattAttributes.RECOIL_TELEMETRY_UUID,
                GattAttributes.RECOIL_COMMAND_UUID, GattAttributes.RECOIL_CONFIG_UUID,
                GattAttributes.RECOIL_ID_UUID})
            recoil.addCharacteristic(new BluetoothGattCharacteristic(UUID.fromString(uuid),
                    BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_WRITE
                            | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ | BluetoothGattCharacteristic.PERMISSION_WRITE));
        return recoil;
    }

    @Test
    public void coveredActivityKeepsTelemetryAndDoesNotReconnectHealthyGunOnReturn() {
        scenario.moveToState(Lifecycle.State.CREATED);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertFalse((boolean) get("mActivityResumed"));
            assertTrue((boolean) get("mGattReceiverRegistered"));
            assertTrue((boolean) get("mBluetoothReceiverRegistered"));
            assertTrue((boolean) get("mNetworkReceiverRegistered"));
            set("mTelemetryCharacteristic", new BluetoothGattCharacteristic(
                    BluetoothLeService.UUID_RECOIL_TELEMETRY, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0));
            invoke("startConnectionTest");
            set("mCommunicating", true);
            byte[] telemetry = new byte[20];
            telemetry[1] = Globals.getInstance().mPlayerID;
            ((BroadcastReceiver) get("mGattUpdateReceiver")).onReceive(activity,
                    new Intent(BluetoothLeService.TELEMETRY_DATA_AVAILABLE)
                            .putExtra(BluetoothLeService.EXTRA_DATA, telemetry));
            Runnable watchdog = (Runnable) get("mConnectionTestRunnable");
            ((Handler) get("connectionTestHandler")).removeCallbacksAndMessages(null);
            watchdog.run();
            ((Handler) get("connectionTestHandler")).removeCallbacksAndMessages(null);
            assertSame(bluetooth, get("mBluetoothLeService"));
            assertTrue((boolean) get("mConnected"));
            assertEquals(0, bluetooth.closes);
        });
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.onActivity(current -> {
            assertSame(bluetooth, get("mBluetoothLeService"));
            assertEquals(0, bluetooth.connections);
            assertEquals(0, bluetooth.closes);
        });
    }

    @Test
    public void missingTelemetryStillTriggersRecoveryWhileCovered() {
        scenario.moveToState(Lifecycle.State.CREATED);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            invoke("startConnectionTest");
            ((Handler) get("connectionTestHandler")).removeCallbacksAndMessages(null);
            ((Runnable) get("mConnectionTestRunnable")).run();
            assertNull(get("mBluetoothLeService"));
            assertEquals(1, bluetooth.closes);
            assertTrue((boolean) get("mPrimaryReconnectActive"));
            assertNull(get("mBlasterDisconnectDialog"));
            // Keep the scheduled retry pending across resume without letting
            // a fake disconnect start a hardware scan on the test device.
            Runnable retry = (Runnable) get("mPrimaryReconnectRunnable");
            assertTrue(retry != null);
            ((Handler) get("mWeaponPairingHandler")).removeCallbacks(retry);
        });
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.onActivity(current -> {
            assertTrue((boolean) get("mPrimaryReconnectActive"));
            invoke("cancelPrimaryReconnect");
        });
    }

    @Test
    public void failureFromStoppedScanCannotClearConnectedWeapon() {
        scenario.onActivity(current -> {
            ScanCallback callback = beginFakeScan();
            invoke("stopBLEScan");
            callback.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
            assertSame(bluetooth, get("mBluetoothLeService"));
            assertEquals("unchanged", status().getText().toString());
            assertTrue((boolean) get("mCommunicating"));
        });
    }

    @Test
    public void singleResultFromStoppedScanCannotStartBinding() {
        assertStoppedResultIgnored(false);
    }

    @Test
    public void batchedResultFromStoppedScanCannotStartBinding() {
        assertStoppedResultIgnored(true);
    }

    private void assertStoppedResultIgnored(boolean batch) {
        scenario.onActivity(current -> {
            ScanCallback callback = beginFakeScan();
            // Prevent the old implementation from making a real test binding.
            set("mBLEServiceBound", true);
            invoke("stopBLEScan");
            deliver(callback, batch);
            assertEquals("unchanged", status().getText().toString());
            assertSame(bluetooth, get("mBluetoothLeService"));
        });
    }

    @Test
    public void failureFromPreviousScanCannotStopReplacementScan() {
        scenario.onActivity(current -> {
            ScanCallback old = beginFakeScan();
            ScanCallback replacement = beginFakeScan();
            old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
            assertTrue((boolean) get("mScanning"));
            assertSame(replacement, get("mLeScanCallback"));
            assertSame(bluetooth, get("mBluetoothLeService"));
        });
    }

    @Test
    public void singleResultFromPreviousScanCannotStopReplacementScan() {
        assertPreviousResultIgnored(false);
    }

    @Test
    public void batchedResultFromPreviousScanCannotStopReplacementScan() {
        assertPreviousResultIgnored(true);
    }

    private void assertPreviousResultIgnored(boolean batch) {
        scenario.onActivity(current -> {
            ScanCallback old = beginFakeScan();
            ScanCallback replacement = beginFakeScan();
            set("mBLEServiceBound", true);
            deliver(old, batch);
            assertTrue((boolean) get("mScanning"));
            assertSame(replacement, get("mLeScanCallback"));
            assertEquals("unchanged", status().getText().toString());
        });
    }

    @Test
    public void currentMatchingScanResultIsHandledOnlyOnce() {
        scenario.onActivity(current -> {
            ScanCallback callback = beginFakeScan();
            set("mBLEServiceBound", true);
            deliver(callback, false);
            assertFalse((boolean) get("mScanning"));
            assertEquals(current.getString(R.string.connect_status_connecting), status().getText().toString());
            status().setText("connection is established");
            deliver(callback, true);
            callback.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
            assertEquals("connection is established", status().getText().toString());
            assertSame(bluetooth, get("mBluetoothLeService"));
        });
    }

    @Test
    public void currentScanFailureStillResetsTheConnection() {
        scenario.onActivity(current -> {
            ScanCallback callback = beginFakeScan();
            callback.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
            assertFalse((boolean) get("mScanning"));
            assertNull(get("mBluetoothLeService"));
            assertEquals(1, bluetooth.closes);
            assertEquals(ADDRESS, get("mDeviceAddress"));
            assertTrue((boolean) get("mPrimaryReconnectActive"));
            assertTrue(get("mPrimaryReconnectRunnable") != null);
            assertEquals(current.getString(R.string.connect_status_reconnecting),
                    status().getText().toString());
            invoke("cancelPrimaryReconnect");
        });
    }

    @Test
    public void repeatedDisconnectKeepsOneRetryAndManualCancelStopsIt() {
        scenario.onActivity(current -> {
            invoke("handleDisconnect");
            Runnable retry = (Runnable) get("mPrimaryReconnectRunnable");
            assertTrue(retry != null);
            invoke("handleDisconnect");
            assertSame(retry, get("mPrimaryReconnectRunnable"));
            invoke("cancelPrimaryReconnect");
            assertNull(get("mPrimaryReconnectRunnable"));
            assertFalse((boolean) get("mPrimaryReconnectActive"));
            assertEquals(ADDRESS, get("mDeviceAddress"));
        });
    }

    @Test
    public void savedGunStartsReconnectLoopFromStartScreen() {
        scenario.onActivity(current -> {
            invoke("cancelPrimaryReconnect");
            set("mConnected", false);
            set("mCommunicating", false);
            set("mBluetoothLeService", null);
            set("mLastPrimaryConnectAttemptAt", SystemClock.elapsedRealtime());
            set("mDeviceAddress", "");
            invoke("startSavedGunReconnectOnLaunch");
            assertFalse((boolean) get("mPrimaryReconnectActive"));

            set("mDeviceAddress", ADDRESS);
            invoke("startSavedGunReconnectOnLaunch");
            assertTrue((boolean) get("mPrimaryReconnectActive"));
            assertTrue(get("mPrimaryReconnectRunnable") != null);
            invoke("cancelPrimaryReconnect");
        });
    }

    @Test
    public void staleGattDisconnectAfterReceiverUnregistrationIsIgnored() {
        scenario.onActivity(current -> {
            set("mGattReceiverRegistered", false);
            ((BroadcastReceiver) get("mGattUpdateReceiver")).onReceive(current,
                    new Intent(BluetoothLeService.ACTION_GATT_DISCONNECTED));

            assertSame(bluetooth, get("mBluetoothLeService"));
            assertTrue((boolean) get("mConnected"));
            assertTrue((boolean) get("mCommunicating"));
        });
    }

    @Test
    public void connectedBlasterPromptsForHeldTriggerIfTelemetryIsStillMissing() {
        scenario.onActivity(current -> {
            set("mGattReceiverRegistered", true);
            ((BroadcastReceiver) get("mGattUpdateReceiver")).onReceive(current,
                    new Intent(BluetoothLeService.ACTION_GATT_CONNECTED));
            Runnable hint = (Runnable) get("mWeaponSyncTriggerHintRunnable");
            assertTrue(hint != null);
            assertFalse((boolean) get("mCommunicating"));

            hint.run(); // Simulate the two-second delayed callback.

            assertEquals(current.getString(R.string.connect_status_hold_trigger),
                    status().getText().toString());
            assertTrue((boolean) get("mWeaponSyncTriggerHintShown"));
            ((BroadcastReceiver) get("mGattUpdateReceiver")).onReceive(current,
                    new Intent(BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED));
            assertEquals(current.getString(R.string.connect_status_hold_trigger),
                    status().getText().toString());
        });
    }

    @Test
    public void telemetryBeforeTheDelayPreventsTheTriggerPrompt() {
        scenario.onActivity(current -> {
            set("mGattReceiverRegistered", true);
            ((BroadcastReceiver) get("mGattUpdateReceiver")).onReceive(current,
                    new Intent(BluetoothLeService.ACTION_GATT_CONNECTED));
            Runnable hint = (Runnable) get("mWeaponSyncTriggerHintRunnable");
            set("mCommunicating", true);

            hint.run();

            assertEquals(current.getString(R.string.connect_status_communicating),
                    status().getText().toString());
            assertFalse((boolean) get("mWeaponSyncTriggerHintShown"));
        });
    }

    @Test
    public void sharedLobbyDoesNotOpenTheOldStartWizardAfterPairing() {
        scenario.onActivity(current -> {
            set("mCommunicating", false);
            invoke("maybeShowStartWizard");
            assertNull(get("mStartWizardDialog"));

            set("mCommunicating", true);
            invoke("maybeShowStartWizard");
            assertNull(get("mStartWizardDialog"));
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(current -> {
            invoke("maybeShowStartWizard");
            assertNull(get("mStartWizardDialog"));
        });
    }

    @Test
    public void lobbyHostCanChangeModeButJoinedPlayerCannot() {
        scenario.onActivity(current -> {
            PopupMenu menu = new PopupMenu(current, current.findViewById(R.id.use_network_button));
            set("mNetworkPopup", menu);
            invokeNetworkMenu(4); // Hosting a lobby.
            assertTrue(menu.getMenu().findItem(R.id.game_mode_item) != null);
            invokeNetworkMenu(3); // Joined as a player.
            assertNull(menu.getMenu().findItem(R.id.game_mode_item));
        });
    }

    @Test
    public void destroyingActivityDismissesTheWeaponDisconnectDialog() {
        scenario.onActivity(current -> {
            invoke("showWeaponDisconnect");
            assertTrue(get("mBlasterDisconnectDialog") != null);
        });

        scenario.close();
        scenario = null;

        assertNull(get("mBlasterDisconnectDialog"));
    }

    @Test
    public void destroyingActivityCancelsTheScanAndConnectionTimeout() {
        scenario.onActivity(current -> {
            beginFakeScan();
            invoke("startConnectFailTest");
        });
        scenario.close();
        scenario = null;
        assertFalse((boolean) get("mScanning"));
        assertNull(get("mLeScanCallback"));
        assertNull(get("mConnectFailTimer"));
    }

    @Test
    public void staleBindingCannotReplaceTheCurrentBluetoothService() {
        scenario.onActivity(current -> {
            ServiceConnection old = beginFakeBinding();
            ServiceConnection replacement = beginFakeBinding();
            RecordingBluetoothService staleService = new RecordingBluetoothService();
            old.onServiceConnected(null, staleService.onBind(new Intent()));
            assertSame(bluetooth, get("mBluetoothLeService"));
            assertSame(replacement, get("mBLEServiceConnection"));
            assertEquals(0, staleService.connections);
        });
    }

    @Test
    public void staleBindingDisconnectCannotClearTheCurrentBluetoothService() {
        scenario.onActivity(current -> {
            ServiceConnection old = beginFakeBinding();
            beginFakeBinding();
            old.onServiceDisconnected(null);
            assertSame(bluetooth, get("mBluetoothLeService"));
        });
    }

    @Test
    public void cancelledBindingCannotRestartTheBluetoothConnection() {
        scenario.onActivity(current -> {
            ServiceConnection callback = beginFakeBinding();
            set("mBLEServiceBound", false);
            callback.onServiceConnected(null, bluetooth.onBind(new Intent()));
            assertEquals(0, bluetooth.connections);
        });
    }

    @Test
    public void currentBindingStillInitializesAndConnectsTheWeapon() {
        scenario.onActivity(current -> {
            ServiceConnection callback = beginFakeBinding();
            callback.onServiceConnected(null, bluetooth.onBind(new Intent()));
            assertEquals(1, bluetooth.initializations);
            assertEquals(1, bluetooth.connections);
            assertEquals(ADDRESS, bluetooth.address);
            callback.onServiceDisconnected(null);
            assertNull(get("mBluetoothLeService"));
            assertTrue((boolean) get("mPrimaryReconnectActive"));
            // Stop the retry on this same UI turn, before it starts a real scan.
            invoke("cancelPrimaryReconnect");
        });
    }

    private ScanCallback beginFakeScan() {
        ScanCallback callback = (ScanCallback) invoke("createLEScanCallback");
        set("mLeScanCallback", callback);
        set("mScanning", true);
        return callback;
    }

    private ServiceConnection beginFakeBinding() {
        ServiceConnection callback = (ServiceConnection) invoke("createBLEServiceConnection");
        set("mBLEServiceConnection", callback);
        set("mBLEServiceBound", true);
        return callback;
    }

    private static void deliver(ScanCallback callback, boolean batch) {
        // Android 5 emulators have no default adapter. Use the same local
        // transport as the GATT tests for the lifetime of this scan result.
        try (BluetoothTestAdapter adapter = BluetoothAdapter.getDefaultAdapter() == null
                ? new BluetoothTestAdapter(() -> {
                    throw new AssertionError("A fake scan must never open GATT");
                }) : null) {
            ScanResult result = new ScanResult(BluetoothAdapter.getDefaultAdapter()
                    .getRemoteDevice(ADDRESS), null, -60, 0);
            if (batch) callback.onBatchScanResults(Collections.singletonList(result));
            else callback.onScanResult(0, result);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private TextView status() { return activity.findViewById(R.id.connect_status_tv); }

    private Object get(String name) {
        try {
            Field field = FullscreenActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private void set(String name, Object value) {
        try {
            Field field = FullscreenActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(activity, value);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private Object invoke(String name) {
        try {
            Method method = FullscreenActivity.class.getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private void invokeNetworkMenu(int state) {
        try {
            Method method = FullscreenActivity.class.getDeclaredMethod("setNetworkMenu", int.class);
            method.setAccessible(true);
            method.invoke(activity, state);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static final class RecordingBluetoothService extends BluetoothLeService {
        int initializations;
        int connections;
        int closes;
        int notifications;
        int reads;
        int writes;
        boolean connected;
        List<BluetoothGattService> services = Collections.emptyList();
        String address;

        @Override public boolean initialize() { initializations++; return true; }
        @Override public synchronized boolean connect(String address) {
            connections++;
            this.address = address;
            return true;
        }
        @Override public synchronized void close() { closes++; super.close(); }
        @Override public synchronized boolean isConnected() { return connected; }
        @Override public List<BluetoothGattService> getSupportedGattServices() { return services; }
        @Override public synchronized void readCharacteristic(BluetoothGattCharacteristic characteristic) { reads++; }
        @Override public synchronized void writeCharacteristic(BluetoothGattCharacteristic characteristic, byte[] value) { writes++; }
        @Override public synchronized void setCharacteristicNotification(BluetoothGattCharacteristic characteristic, boolean enabled) { notifications++; }
    }
}
