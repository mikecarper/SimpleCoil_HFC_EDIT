package com.simplecoil.simplecoil;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.function.Supplier;

/** Process-local adapter for Android 5.x GATT tests, including emulators without a radio. */
final class BluetoothTestAdapter implements AutoCloseable {
    private final Field defaultAdapterField = field(BluetoothAdapter.class, "sAdapter");
    private final Field deviceServiceField = field(BluetoothDevice.class, "sService");
    final BluetoothAdapter original = BluetoothAdapter.getDefaultAdapter();
    final Object originalService = deviceServiceField.get(null);
    final Object adapterService;

    BluetoothTestAdapter(Supplier<Object> gatt) throws Exception {
        // Install before creating devices. LG also checks the default adapter
        // during GATT close/disconnect, so keep it installed through teardown.
        Class<?> adapterServiceType = Class.forName("android.bluetooth.IBluetooth");
        adapterService = Proxy.newProxyInstance(adapterServiceType.getClassLoader(),
                new Class<?>[]{adapterServiceType}, (proxy, method, args) -> {
                    if (method.getName().equals("getState")) return BluetoothAdapter.STATE_ON;
                    if (method.getName().equals("getRemoteName")) return "SRG1";
                    if (method.getName().equals("getBleQmState"))
                        return field(BluetoothAdapter.class, "STATE_BLE_QM_ON").getInt(null);
                    throw new AssertionError("Unexpected adapter operation: " + method.getName());
                });
        Class<?> managerType = Class.forName("android.bluetooth.IBluetoothManager");
        Object manager = Proxy.newProxyInstance(managerType.getClassLoader(), new Class<?>[]{managerType},
                (proxy, method, args) -> {
                    if (method.getName().equals("registerAdapter")) return adapterService;
                    if (method.getName().equals("unregisterAdapter")) return null;
                    if (method.getName().equals("getBluetoothGatt")) return gatt.get();
                    if (method.getName().equals("getBleQmState"))
                        return field(BluetoothAdapter.class, "STATE_BLE_QM_ON").getInt(null);
                    throw new AssertionError("Unexpected adapter-manager operation: " + method.getName());
                });
        Constructor<BluetoothAdapter> constructor = BluetoothAdapter.class.getDeclaredConstructor(managerType);
        constructor.setAccessible(true);
        BluetoothAdapter fakeAdapter = constructor.newInstance(manager);
        defaultAdapterField.set(null, fakeAdapter);
    }

    @Override public void close() throws IllegalAccessException {
        defaultAdapterField.set(null, original);
        // BluetoothDevice caches the adapter binder separately.
        deviceServiceField.set(null, originalService);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
