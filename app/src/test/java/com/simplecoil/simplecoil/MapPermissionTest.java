package com.simplecoil.simplecoil;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.FragmentActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 34)
public class MapPermissionTest {
    private static final String FINE = Manifest.permission.ACCESS_FINE_LOCATION;
    private static final String COARSE = Manifest.permission.ACCESS_COARSE_LOCATION;

    // Exercise the real fragment lifecycle and location subscription without native rendering.
    public static class HeadlessMap extends MapFragment {
        @Override public View onCreateView(LayoutInflater inflater, ViewGroup parent, Bundle state) {
            return null;
        }
    }

    @Test public void approximateLocationDoesNotCauseRepeatedPromptsOrStartTracking() {
        checkLocationRequest(new String[]{FINE, COARSE});
    }

    @Test @Config(sdk = 28)
    public void olderAndroidStillRequestsFineLocationOnce() {
        checkLocationRequest(new String[]{FINE});
    }

    private void checkLocationRequest(String[] expected) {
        Globals globals = Globals.getInstance();
        boolean previous = globals.mUseGPS;
        globals.mUseGPS = true;
        try (ActivityController<FragmentActivity> controller =
                     Robolectric.buildActivity(FragmentActivity.class).setup()) {
            FragmentActivity activity = controller.get();
            LocationManager manager = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
            // Config.NONE omits the permission AndroidX adds to the merged manifest.
            shadowOf(activity.getApplication()).grantPermissions(
                    activity.getPackageName() + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION");
            shadowOf(activity.getApplication()).denyPermissions(FINE, COARSE);
            HeadlessMap map = new HeadlessMap();
            activity.getSupportFragmentManager().beginTransaction().add(map, "map").commitNow();
            ShadowActivity.PermissionsRequest request = shadowOf(activity).getLastRequestedPermission();
            assertArrayEquals(expected, request.requestedPermissions);
            shadowOf(activity.getApplication()).grantPermissions(COARSE);
            map.onRequestPermissionsResult(1, new String[]{COARSE, FINE},
                    new int[]{PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED});
            controller.pause().resume();
            map.enableGPS(true); // A subsequent roster update must respect the same choice.
            assertSame(request, shadowOf(activity).getLastRequestedPermission());
            assertTrue(shadowOf(manager).getLocationUpdateListeners().isEmpty());

            controller.pause();
            shadowOf(activity.getApplication()).grantPermissions(FINE);
            controller.resume();
            assertFalse(shadowOf(manager).getLocationUpdateListeners().isEmpty());
        } finally {
            globals.mUseGPS = previous;
        }
    }
}
