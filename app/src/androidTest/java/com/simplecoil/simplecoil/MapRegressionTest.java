package com.simplecoil.simplecoil;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.location.Location;
import android.location.LocationListener;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.core.content.ContextCompat;

import com.mousebird.maply.ComponentObject;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Exercises the real map controller with cached locations and controlled callbacks. */
@RunWith(AndroidJUnit4.class)
public class MapRegressionTest {
    private ActivityScenario<FullscreenActivity> scenario;
    private FullscreenActivity activity;
    private MapFragment map;
    private boolean originalUseGPS;
    private byte originalPlayerID;
    private int originalGameMode;
    private int originalGPSMode;
    private int originalGameState;
    private InetAddress originalServerIP;
    private int originalMapTilePort;
    private Globals.LocalGpsFix originalLocalGpsFix;
    private Map<Byte, Globals.GPSData> originalLocations;
    private final List<Intent> locationUpdates = new CopyOnWriteArrayList<>();
    private Context receiverContext;
    private final BroadcastReceiver locationReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            locationUpdates.add(new Intent(intent));
        }
    };

    @Test
    public void laptopTileUrlUsesAdvertisedHostAndPort() throws Exception {
        assertEquals("http://192.168.137.1:17512/tiles/", MapFragment.laptopTileBaseUrl(
                InetAddress.getByName("192.168.137.1"), 17512));
        assertNull(MapFragment.laptopTileBaseUrl(InetAddress.getByName("192.168.137.1"), 0));
    }

    @Before
    public void setUp() throws Exception {
        // A sleeping API 22 device leaves the activity stopped even though
        // ActivityScenario can already invoke its callbacks. Wake it before launch.
        try (InputStream wake = new ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().getUiAutomation()
                        .executeShellCommand("input keyevent KEYCODE_WAKEUP"))) {
            while (wake.read() != -1) { }
        }
        Globals globals = Globals.getInstance();
        originalUseGPS = globals.mUseGPS;
        originalPlayerID = globals.mPlayerID;
        originalGameMode = globals.mGameMode;
        originalGPSMode = globals.mGPSMode;
        originalGameState = globals.mGameState;
        originalServerIP = globals.mServerIP;
        originalMapTilePort = globals.mMapTilePort;
        originalLocalGpsFix = globals.mLocalGpsFix;
        Globals.getmGPSDataSemaphore();
        try {
            originalLocations = new HashMap<>(globals.mGPSData);
            globals.mGPSData.clear();
        } finally { globals.mGPSDataSemaphore.release(); }
        globals.mUseGPS = false;
        globals.mGameState = Globals.GAME_STATE_NONE;
        globals.mServerIP = null;
        globals.mMapTilePort = 0;
        scenario = ActivityScenario.launch(FullscreenActivity.class);
        scenario.onActivity(current -> {
            // Keep lobby refreshes from hiding the map while its controller starts.
            globals.mGameState = Globals.GAME_STATE_RUNNING;
            current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
            current.findViewById(R.id.lobby_panel).setVisibility(View.GONE);
            current.findViewById(R.id.lobby_action_bar).setVisibility(View.GONE);
            current.findViewById(R.id.connect_layout).setVisibility(View.GONE);
            current.findViewById(R.id.play_layout).setVisibility(View.VISIBLE);
            // The gameplay map starts hidden. Its native controller needs a
            // visible surface before it can initialize the test's markers.
            current.findViewById(R.id.map_fragment).setVisibility(View.VISIBLE);
            current.getSupportFragmentManager().executePendingTransactions();
        });
        long deadline = SystemClock.elapsedRealtime() + 5000;
        boolean[] ready = new boolean[1];
        String[] mapState = new String[1];
        do {
            scenario.onActivity(current -> {
                activity = current;
                map = (MapFragment) current.getSupportFragmentManager().findFragmentById(R.id.map_fragment);
                ready[0] = map != null && get("mPlayerMarkers") != null;
                View view = map == null ? null : map.getView();
                mapState[0] = map == null ? "fragment missing" : view == null ? "view missing"
                        : "shown=" + view.isShown() + ", size=" + view.getWidth() + "x" + view.getHeight()
                        + ", resumed=" + map.isResumed() + ", lifecycle=" + map.getLifecycle().getCurrentState()
                        + ", attached=" + view.isAttachedToWindow() + ", parent=" + view.getParent()
                        + ", activity=" + current.getLifecycle().getCurrentState()
                        + ", window=" + current.getWindow().getDecorView().getWidth() + "x"
                        + current.getWindow().getDecorView().getHeight();
            });
            if (!ready[0]) Thread.sleep(20);
        } while (!ready[0] && SystemClock.elapsedRealtime() < deadline);
        assertTrue("Map controller did not finish starting: " + mapState[0], ready[0]);
        scenario.onActivity(current -> {
            globals.mPlayerID = 1;
            globals.mGameMode = Globals.GAME_MODE_2TEAMS;
            globals.mGPSMode = Globals.GPS_ALL;
            globals.mUseGPS = true;
            set("currentBestLocation", null);
            useDummyLocationListener();
            map.enableGPS(true);
        });
        receiverContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ContextCompat.registerReceiver(receiverContext, locationReceiver,
                new IntentFilter(NetMsg.NETMSG_GPSLOCUPDATE), ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @After
    public void tearDown() {
        if (receiverContext != null) receiverContext.unregisterReceiver(locationReceiver);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = false;
        if (scenario != null) {
            scenario.onActivity(current -> {
                if (map != null) map.enableGPS(false);
            });
            scenario.close();
        }
        globals.mUseGPS = originalUseGPS;
        globals.mPlayerID = originalPlayerID;
        globals.mGameMode = originalGameMode;
        globals.mGPSMode = originalGPSMode;
        globals.mGameState = originalGameState;
        globals.mServerIP = originalServerIP;
        globals.mMapTilePort = originalMapTilePort;
        globals.mLocalGpsFix = originalLocalGpsFix;
        if (originalLocations != null) {
            Globals.getmGPSDataSemaphore();
            try {
                globals.mGPSData.clear();
                globals.mGPSData.putAll(originalLocations);
            } finally { globals.mGPSDataSemaphore.release(); }
        }
    }

    @Test
    public void reenablingGpsRestoresStationaryPlayerMarkers() {
        scenario.onActivity(current -> {
            showPlayers();
            map.enableGPS(false);
            assertNull(marker(2));
            assertNull(marker(17));
            useDummyLocationListener();
            map.enableGPS(true);
            assertNotNull("Cached teammate was not restored", marker(2));
            assertNotNull("Cached enemy was not restored", marker(17));
        });
    }

    @Test
    public void teammateOnlyModeRemovesStationaryEnemiesImmediately() {
        scenario.onActivity(current -> {
            showPlayers();
            Globals.getInstance().mGPSMode = Globals.GPS_TEAMMATE;
            receive(new Intent(NetMsg.NETMSG_GPSSETTING));
            assertNotNull(marker(2));
            assertNull("Enemy remained visible after teammate-only mode was selected", marker(17));
        });
    }

    @Test
    public void temporaryRevealAndExpiryRedrawStationaryMarkers() {
        scenario.onActivity(current -> {
            Globals globals = Globals.getInstance();
            long original = globals.mGpsReveals;
            try {
                showPlayers();
                globals.mGPSMode = Globals.GPS_TEAMMATE;
                globals.mGpsReveals = 0;
                receive(new Intent(NetMsg.NETMSG_GPSSETTING));
                assertNull(marker(17));
                Intent change = new Intent(NetMsg.NETMSG_GPSDATAUPDATE)
                        .putExtra(com.simplecoil.protocol.GpsDelta.REVEALS, true);
                globals.mGpsReveals = 1L << 16;
                receive(change);
                assertNotNull(marker(17));
                globals.mGpsReveals = 0;
                receive(change);
                assertNull(marker(17));
                assertNotNull(marker(2));
            } finally {
                globals.mGpsReveals = original;
            }
        });
    }

    @Test
    public void allPlayersModeRestoresStationaryEnemiesImmediately() {
        scenario.onActivity(current -> {
            Globals.getInstance().mGPSMode = Globals.GPS_TEAMMATE;
            putLocation(2, 10);
            putLocation(17, 20);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertNotNull(marker(2));
            assertNull(marker(17));
            Globals.getInstance().mGPSMode = Globals.GPS_ALL;
            receive(new Intent(NetMsg.NETMSG_GPSSETTING));
            assertNotNull("Cached enemy was not restored after changing visibility", marker(17));
        });
    }

    @Test
    public void gameModeChangeRecomputesMarkerTeamsWithoutMovement() {
        scenario.onActivity(current -> {
            Globals.getInstance().mGPSMode = Globals.GPS_TEAMMATE;
            putLocation(10, 10); // A teammate in two-team mode, an enemy in four-team mode.
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertNotNull(marker(10));
            Globals.getInstance().mGameMode = Globals.GAME_MODE_4TEAMS;
            receive(new Intent(NetMsg.NETMSG_LISTPLAYERS));
            assertNull("Old team assignment kept an enemy marker visible", marker(10));
        });
    }

    @Test
    public void repeatedFullRefreshDoesNotEraseStationaryPlayers() {
        scenario.onActivity(current -> {
            showPlayers();
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE).putExtra(NetMsg.INTENT_FULLUPDATE, true));
            assertNotNull(marker(2));
            assertNotNull(marker(17));
        });
    }

    @Test
    public void unchangedFullRefreshKeepsExistingNativeMarkers() {
        scenario.onActivity(current -> {
            showPlayers();
            ComponentObject teammate = marker(2);
            ComponentObject enemy = marker(17);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE).putExtra(NetMsg.INTENT_FULLUPDATE, true));
            assertSame(teammate, marker(2));
            assertSame(enemy, marker(17));
        });
    }

    @Test
    public void disablingGpsRemovesMarkersWithoutALocationSubscription() {
        scenario.onActivity(current -> {
            showPlayers();
            set("mLocationListener", null);
            map.enableGPS(false);
            assertNull("Teammate survived GPS disable without a local subscription", marker(2));
            assertNull(marker(17));
        });
    }

    @Test
    public void disabledGpsIgnoresQueuedPlayerUpdates() {
        scenario.onActivity(current -> {
            showPlayers();
            Globals.getInstance().mUseGPS = false;
            map.enableGPS(false);
            putLocation(2, 15);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertNull("Queued update recreated a marker after GPS was disabled", marker(2));
            assertTrue(Globals.getInstance().mGPSData.get((byte) 2).hasUpdate);
        });
    }

    @Test
    public void pausedMapIgnoresQueuedPlayerUpdates() {
        scenario.onActivity(current -> {
            showPlayers();
            whilePaused(() -> {
                putLocation(2, 15);
                receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
                assertNull("Queued update recreated a paused map's marker", marker(2));
                assertTrue(Globals.getInstance().mGPSData.get((byte) 2).hasUpdate);
            });
        });
    }

    @Test
    public void permissionGrantedAfterDisableDoesNotRestartLocationUpdates() {
        scenario.onActivity(current -> {
            map.enableGPS(false);
            grantPermission();
            assertNull("Delayed permission result restarted disabled GPS", get("mLocationListener"));
        });
    }

    @Test
    public void permissionGrantedWhilePausedDoesNotRestartLocationUpdates() {
        scenario.onActivity(current -> whilePaused(() -> {
            grantPermission();
            assertNull("Delayed permission result restarted paused GPS", get("mLocationListener"));
        }));
    }

    @Test
    public void permissionGrantedWhileActiveStillRegistersLocationUpdates() {
        scenario.onActivity(current -> {
            set("mLocationListener", null);
            grantPermission();
            assertNotNull(get("mLocationListener"));
        });
    }

    @Test
    public void unchangedIncrementalUpdateKeepsExistingMarkers() {
        scenario.onActivity(current -> {
            showPlayers();
            ComponentObject teammate = marker(2);
            ComponentObject enemy = marker(17);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertSame(teammate, marker(2));
            assertSame(enemy, marker(17));
        });
    }

    @Test
    public void incrementalUpdateReplacesOnlyTheMovedPlayersMarker() {
        scenario.onActivity(current -> {
            showPlayers();
            ComponentObject teammate = marker(2);
            ComponentObject enemy = marker(17);
            putLocation(2, 15);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertNotNull(marker(2));
            assertNotSame(teammate, marker(2));
            assertSame(enemy, marker(17));
        });
    }

    @Test
    public void markerBitmapsAreReusedAcrossLocationAndRosterRefreshes() {
        scenario.onActivity(current -> {
            showPlayers();
            Bitmap teammate = (Bitmap) get("mTeammateMarkerIcon");
            Bitmap enemy = (Bitmap) get("mEnemyMarkerIcon");
            assertNotNull(teammate);
            assertNotNull(enemy);

            map.makeUseOfNewLocation(location(30, 40, 1000));
            receive(new Intent(NetMsg.NETMSG_LISTPLAYERS));
            Bitmap local = (Bitmap) get("mYouMarkerIcon");
            assertNotNull(local);

            putLocation(2, 15);
            receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
            assertSame(local, get("mYouMarkerIcon"));
            assertSame(teammate, get("mTeammateMarkerIcon"));
            assertSame(enemy, get("mEnemyMarkerIcon"));
        });
    }

    @Test
    public void rosterUpdateRepublishesAStationaryPlayersLocation() throws Exception {
        assertStationaryLocationRepublished(NetMsg.NETMSG_LISTPLAYERS);
    }

    @Test
    public void gpsSettingsUpdateRepublishesAStationaryPlayersLocation() throws Exception {
        assertStationaryLocationRepublished(NetMsg.NETMSG_GPSSETTING);
    }

    private void assertStationaryLocationRepublished(String action) throws Exception {
        scenario.onActivity(current -> map.makeUseOfNewLocation(location(10, 20, 1000)));
        awaitLocationUpdates(1);
        scenario.onActivity(current -> receive(new Intent(action)));
        awaitLocationUpdates(2);
        assertEquals(10, locationUpdates.get(1).getDoubleExtra(NetMsg.INTENT_LONGITUDE, -1), 0);
        assertEquals(20, locationUpdates.get(1).getDoubleExtra(NetMsg.INTENT_LATITUDE, -1), 0);
    }

    @Test
    public void defaultZeroCoordinatesAreNotAcceptedAsAGpsFix() {
        scenario.onActivity(current -> {
            map.makeUseOfNewLocation(location(0, 0, 1000));
            assertNull(get("currentBestLocation"));
        });
    }

    @Test
    public void equatorAndPrimeMeridianAreAcceptedAsValidFixes() {
        assertTrue(Globals.isValidCoordinates(10, 0));
        assertTrue(Globals.isValidCoordinates(0, 20));
        assertTrue(Globals.isValidCoordinates(-0.0, 20));
        assertTrue(Globals.isValidCoordinates(10, -0.0));
        assertFalse(Globals.isValidCoordinates(0, 0));
    }

    @Test
    public void unchangedLocationCallbacksDoNotFloodTheNetwork() throws Exception {
        scenario.onActivity(current -> map.makeUseOfNewLocation(location(10, 20, 1000)));
        awaitLocationUpdates(1);
        scenario.onActivity(current -> {
            for (int i = 1; i <= 5; i++)
                map.makeUseOfNewLocation(location(10, 20, 1000 + i));
        });
        assertNoAdditionalLocationUpdates();
    }

    @Test
    public void freshStationaryLocationPublishesAFiveSecondHeartbeat() throws Exception {
        scenario.onActivity(current -> map.makeUseOfNewLocation(location(10, 20, 1000)));
        awaitLocationUpdates(1);
        scenario.onActivity(current -> {
            set("mLastLocationBroadcastElapsedMs", SystemClock.elapsedRealtime() - 5000);
            map.makeUseOfNewLocation(location(10, 20, 1001));
        });
        awaitLocationUpdates(2);
        Intent heartbeat = locationUpdates.get(1);
        assertTrue(Globals.isFreshGpsFix(heartbeat.getLongExtra(
                NetMsg.INTENT_GPS_FIX_ELAPSED_MS, 0), SystemClock.elapsedRealtime()));
        assertEquals(10, heartbeat.getDoubleExtra(NetMsg.INTENT_LONGITUDE, 0), 0);
        assertEquals(20, heartbeat.getDoubleExtra(NetMsg.INTENT_LATITUDE, 0), 0);
    }

    @Test
    public void localLocationBroadcastCopiesProviderAndAccuracyWithoutRounding() throws Exception {
        scenario.onActivity(current -> {
            Location fix = location(10, 20, 1000);
            fix.setAccuracy(2.75f);
            map.makeUseOfNewLocation(fix);
            // The accepted location and broadcast retain their own metadata snapshot.
            fix.setAccuracy(99);
            fix.setProvider("network");
        });
        awaitLocationUpdates(1);
        Intent fix = locationUpdates.get(0);
        assertTrue(fix.hasExtra(NetMsg.INTENT_GPS_HAS_ACCURACY));
        assertTrue(fix.getBooleanExtra(NetMsg.INTENT_GPS_HAS_ACCURACY, false));
        assertEquals(2.75f, fix.getFloatExtra(NetMsg.INTENT_GPS_ACCURACY_METERS, -1), 0);
        assertEquals("gps", fix.getStringExtra(NetMsg.INTENT_GPS_PROVIDER));
    }

    @Test
    public void localNetworkLocationWithoutAccuracyDoesNotClaimAGoodGpsFix() throws Exception {
        scenario.onActivity(current -> {
            Location fix = location(10, 20, 1000);
            fix.setProvider("network");
            fix.removeAccuracy();
            map.makeUseOfNewLocation(fix);
        });
        awaitLocationUpdates(1);
        Intent fix = locationUpdates.get(0);
        assertTrue(fix.hasExtra(NetMsg.INTENT_GPS_HAS_ACCURACY));
        assertFalse(fix.getBooleanExtra(NetMsg.INTENT_GPS_HAS_ACCURACY, true));
        assertEquals(0, fix.getFloatExtra(NetMsg.INTENT_GPS_ACCURACY_METERS, -1), 0);
        assertEquals("network", fix.getStringExtra(NetMsg.INTENT_GPS_PROVIDER));
    }

    @Test
    public void cachedHeartbeatPreservesMeasurementAgeAndStopsWhenStale() throws Exception {
        scenario.onActivity(current -> {
            Location fix = location(10, 20, 1000);
            long fixAt = SystemClock.elapsedRealtime() - 10_000;
            fix.setElapsedRealtimeNanos(fixAt * 1_000_000L);
            map.makeUseOfNewLocation(fix);
            assertEquals(fixAt, Globals.getInstance().mLocalGpsFix.elapsedMs);
            Location stale = new Location(fix);
            stale.setElapsedRealtimeNanos((SystemClock.elapsedRealtime() - 31_000) * 1_000_000L);
            set("currentBestLocation", stale);
            set("mLastLocationBroadcastElapsedMs", SystemClock.elapsedRealtime() - 5000);
            try {
                java.lang.reflect.Method send = MapFragment.class.getDeclaredMethod("sendLocation", Location.class);
                send.setAccessible(true);
                send.invoke(map, stale);
            } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            assertEquals(fixAt, Globals.getInstance().mLocalGpsFix.elapsedMs);
        });
        awaitLocationUpdates(1);
        assertNoAdditionalLocationUpdates();
    }

    @Test
    public void disabledGpsDoesNotRepublishACachedLocation() throws Exception {
        scenario.onActivity(current -> map.makeUseOfNewLocation(location(10, 20, 1000)));
        awaitLocationUpdates(1);
        scenario.onActivity(current -> {
            Globals.getInstance().mUseGPS = false;
            receive(new Intent(NetMsg.NETMSG_GPSSETTING));
            receive(new Intent(NetMsg.NETMSG_LISTPLAYERS));
        });
        assertNoAdditionalLocationUpdates();
    }

    @Test
    public void cachedPlayerUpdateAtNullIslandDoesNotCreateAMarker() {
        scenario.onActivity(current -> {
            showPlayers();
            double[][] placeholders = {{0, 0}};
            for (double[] coordinates : placeholders) {
                Globals.GPSData location = Globals.getInstance().mGPSData.get((byte) 2);
                location.longitude = coordinates[0];
                location.latitude = coordinates[1];
                location.hasUpdate = true;
                receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
                assertNull(marker(2));
                assertNotNull(marker(17));
            }
        });
    }

    @Test
    public void cachedPlayerOnAnAxisRetainsItsMapMarker() {
        scenario.onActivity(current -> {
            showPlayers();
            for (double[] coordinates : new double[][]{{10, 0}, {0, 20}}) {
                Globals.GPSData location = Globals.getInstance().mGPSData.get((byte) 2);
                location.longitude = coordinates[0];
                location.latitude = coordinates[1];
                location.hasUpdate = true;
                receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
                assertNotNull(marker(2));
            }
        });
    }

    @Test
    public void nullFixCannotReplaceTheCurrentLocation() {
        scenario.onActivity(current -> {
            map.makeUseOfNewLocation(location(10, 20, 1000));
            Object before = get("currentBestLocation");
            map.makeUseOfNewLocation(null);
            assertSame(before, get("currentBestLocation"));
        });
    }

    @Test
    public void nullFirstFixIsNotConsideredBetterThanNoFix() {
        scenario.onActivity(current -> assertFalse(map.isBetterLocation(null, null)));
    }

    @Test
    public void invalidCoordinatesCannotReplaceTheCurrentLocation() {
        scenario.onActivity(current -> {
            map.makeUseOfNewLocation(location(10, 20, 1000));
            Object before = get("currentBestLocation");
            for (double[] coordinates : invalidCoordinates()) {
                // Even a significantly newer fix must not poison the native map's position.
                map.makeUseOfNewLocation(location(coordinates[0], coordinates[1], 200000));
                assertSame(before, get("currentBestLocation"));
            }
        });
    }

    @Test
    public void invalidFirstFixDoesNotBecomeTheCurrentLocation() {
        scenario.onActivity(current -> {
            for (double[] coordinates : invalidCoordinates()) {
                map.makeUseOfNewLocation(location(coordinates[0], coordinates[1], 1000));
                assertNull(get("currentBestLocation"));
            }
        });
    }

    @Test
    public void invalidCachedFixDoesNotRejectAValidReplacement() {
        scenario.onActivity(current -> assertTrue(map.isBetterLocation(
                location(10, 20, 1000), location(Double.NaN, 20, 200000))));
    }

    @Test
    public void locationCacheOwnsASnapshotOfTheCallbackValue() {
        scenario.onActivity(current -> {
            Location callbackValue = location(10, 20, 1000);
            map.makeUseOfNewLocation(callbackValue);
            callbackValue.setLongitude(90);
            callbackValue.setLatitude(80);
            Location saved = (Location) get("currentBestLocation");
            assertEquals(10, saved.getLongitude(), 0);
            assertEquals(20, saved.getLatitude(), 0);
        });
    }

    @Test
    public void nullLocationCallbackDoesNotCrashOrEraseTheMarker() {
        scenario.onActivity(current -> {
            map.makeUseOfNewLocation(location(10, 20, 1000));
            receive(new Intent(NetMsg.NETMSG_LISTPLAYERS));
            ComponentObject before = marker(1);
            assertNotNull(before);
            realLocationListener().onLocationChanged((Location) null);
            assertSame(before, marker(1));
        });
    }

    private LocationListener realLocationListener() {
        try {
            Class<?> listenerClass = Class.forName(MapFragment.class.getName() + "$MyLocationListener");
            Constructor<?> constructor = listenerClass.getDeclaredConstructor(MapFragment.class);
            constructor.setAccessible(true);
            LocationListener listener = (LocationListener) constructor.newInstance(map);
            set("mLocationListener", listener);
            return listener;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static Location location(double longitude, double latitude, long time) {
        Location location = new Location("gps");
        location.setLongitude(longitude);
        location.setLatitude(latitude);
        location.setTime(time);
        location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        location.setAccuracy(5);
        return location;
    }

    private static double[][] invalidCoordinates() {
        return new double[][]{{0, 0}, {Double.NaN, 20}, {10, Double.NaN},
                {Double.POSITIVE_INFINITY, 20}, {10, Double.NEGATIVE_INFINITY},
                {181, 20}, {-181, 20}, {10, 91}, {10, -91}};
    }

    private void awaitLocationUpdates(int expected) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 3000;
        while (locationUpdates.size() < expected && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(20);
        assertEquals("Wrong number of local location broadcasts", expected, locationUpdates.size());
    }

    private void assertNoAdditionalLocationUpdates() throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(100);
        assertEquals(1, locationUpdates.size());
    }

    private void whilePaused(Runnable action) {
        // Keep Android's receiver registrations balanced while exercising the
        // actual fragment callbacks without restarting the whole activity.
        map.onPause();
        try { action.run(); }
        finally { map.onResume(); }
    }

    private void showPlayers() {
        putLocation(2, 10);
        putLocation(17, 20);
        receive(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
        assertNotNull("Teammate marker was not created", marker(2));
        assertNotNull("Enemy marker was not created", marker(17));
        assertFalse(Globals.getInstance().mGPSData.get((byte) 2).hasUpdate);
        assertFalse(Globals.getInstance().mGPSData.get((byte) 17).hasUpdate);
    }

    private void putLocation(int playerID, double longitude) {
        Globals.GPSData location = new Globals.GPSData();
        location.longitude = longitude;
        location.latitude = 20;
        location.team = Globals.getInstance().calcNetworkTeam((byte) playerID);
        location.hasUpdate = true;
        Globals.getmGPSDataSemaphore();
        try { Globals.getInstance().mGPSData.put((byte) playerID, location); }
        finally { Globals.getInstance().mGPSDataSemaphore.release(); }
    }

    private void useDummyLocationListener() {
        set("mLocationListener", new LocationListener() {
            @Override public void onLocationChanged(Location location) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
        });
    }

    private void grantPermission() {
        map.onRequestPermissionsResult(1, new String[]{Manifest.permission.ACCESS_FINE_LOCATION},
                new int[]{PackageManager.PERMISSION_GRANTED});
    }

    private ComponentObject marker(int playerID) { return ((ComponentObject[]) get("mPlayerMarkers"))[playerID]; }

    private void receive(Intent intent) {
        ((BroadcastReceiver) get("mGPSDataReceiver")).onReceive(activity, intent);
    }

    private Object get(String name) {
        try {
            Field field = MapFragment.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(map);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private void set(String name, Object value) {
        try {
            Field field = MapFragment.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(map, value);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
