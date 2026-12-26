// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.xelorr.apitorwasd.core.Protocol;
import io.github.xelorr.apitorwasd.core.Robot;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Bluetooth LE на Android: то же, что ApitorRobot из apitor-ble —
 * поиск по имени «apitort<буква>», подписка на уведомления, авторизация
 * и запись кадров кусками по 20 байт. Все операции GATT идут строго по одной.
 */
@SuppressLint("MissingPermission")
final class BleTransport implements Robot.Transport {
    private static final UUID SERVICE = UUID.fromString(Protocol.UUID_SERVICE);
    private static final UUID WRITE = UUID.fromString(Protocol.UUID_WRITE);
    private static final UUID NOTIFY = UUID.fromString(Protocol.UUID_NOTIFY);
    private static final UUID CCCD = UUID.fromString(Protocol.UUID_CCCD);

    private final Context ctx;

    BleTransport(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private BluetoothAdapter adapter() throws IOException {
        if (!Perms.bluetoothGranted(ctx)) {
            throw new IOException(tr("нет разрешения на Bluetooth — разрешите его приложению (Настройки Android → Приложения)",
                    "no Bluetooth permission — allow it for the app (Android settings → Apps)"));
        }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null) throw new IOException(tr("в телефоне нет Bluetooth", "this phone has no Bluetooth"));
        if (!a.isEnabled()) throw new IOException(tr("Bluetooth выключен — включите его", "Bluetooth is off — turn it on"));
        return a;
    }

    @Override
    public String[] scanOnce(final String product, double timeout) throws Exception {
        BluetoothAdapter a = adapter();
        if (Build.VERSION.SDK_INT < 31 && !Perms.locationOn(ctx)) {
            throw new IOException(tr("на Android до 12 поиск Bluetooth работает только с включённой геолокацией — включите её",
                    "on Android before 12 Bluetooth scanning needs location turned on — turn it on"));
        }
        BluetoothLeScanner scanner = a.getBluetoothLeScanner();
        if (scanner == null) throw new IOException(tr("Bluetooth выключен — включите его", "Bluetooth is off — turn it on"));
        final String[] found = new String[2];
        final int[] failed = {0};
        final CountDownLatch done = new CountDownLatch(1);
        ScanCallback cb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                String name = result.getScanRecord() != null ? result.getScanRecord().getDeviceName() : null;
                if (name == null) {
                    try {
                        name = result.getDevice().getName();
                    } catch (SecurityException ignored) {
                    }
                }
                if (Protocol.nameMatches(name, product)) {
                    synchronized (found) {
                        if (found[0] == null) {
                            found[0] = result.getDevice().getAddress();
                            found[1] = name.trim();
                        }
                    }
                    done.countDown();
                }
            }

            @Override public void onScanFailed(int errorCode) {
                failed[0] = errorCode;
                done.countDown();
            }
        };
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(null, settings, cb);
        try {
            done.await((long) (timeout * 1000), TimeUnit.MILLISECONDS);
        } finally {
            try {
                scanner.stopScan(cb);
            } catch (RuntimeException ignored) {
            }
        }
        if (failed[0] != 0) throw new IOException("scan failed (" + failed[0] + ")");
        synchronized (found) {
            return found[0] == null ? null : found.clone();
        }
    }

    @Override
    public Robot connect(String address, String product, double timeout, Robot.Listener listener) throws Exception {
        BluetoothAdapter a = adapter();
        String addr = address.trim().toUpperCase(Locale.ROOT);
        if (!BluetoothAdapter.checkBluetoothAddress(addr)) {
            throw new IOException(tr("неверный адрес Bluetooth: " + address, "invalid Bluetooth address: " + address));
        }
        BleRobot r = new BleRobot(ctx, a.getRemoteDevice(addr), listener);
        r.open(product, timeout);
        return r;
    }

    // ================================================================ робот
    static final class BleRobot extends BluetoothGattCallback implements Robot {
        private final Context ctx;
        private final BluetoothDevice device;
        private final Robot.Listener listener;
        private final Object opLock = new Object();
        private volatile BluetoothGatt gatt;
        private volatile BluetoothGattCharacteristic writeChar;
        private volatile boolean connected;
        private volatile boolean closing;
        private volatile CountDownLatch pending;
        private volatile int pendingStatus;
        private volatile CountDownLatch connectLatch;
        private volatile int connectStatus;

        BleRobot(Context ctx, BluetoothDevice device, Robot.Listener listener) {
            this.ctx = ctx;
            this.device = device;
            this.listener = listener;
        }

        @Override public boolean isConnected() {
            return connected;
        }

        @Override public String address() {
            return device.getAddress();
        }

        void open(String product, double timeout) throws Exception {
            connectLatch = new CountDownLatch(1);
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    gatt = device.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE);
                } else {
                    gatt = device.connectGatt(ctx, false, this);
                }
                if (gatt == null) throw new IOException("connectGatt returned null");
                if (!connectLatch.await((long) (timeout * 1000), TimeUnit.MILLISECONDS)) {
                    throw new IOException(tr("робот не ответил за " + (int) timeout + " с", "the robot did not answer in " + (int) timeout + " s"));
                }
                if (connectStatus != BluetoothGatt.GATT_SUCCESS || gatt == null) {
                    throw new IOException("GATT status " + connectStatus);
                }
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                await(new Op() {
                    @Override public boolean start() {
                        return gatt.discoverServices();
                    }
                }, 8000, "discoverServices");
                BluetoothGattService svc = gatt.getService(SERVICE);
                if (svc == null) throw new IOException(tr("у устройства нет сервиса Apitor (f0ff)", "the device has no Apitor service (f0ff)"));
                writeChar = svc.getCharacteristic(WRITE);
                final BluetoothGattCharacteristic notify = svc.getCharacteristic(NOTIFY);
                if (writeChar == null || notify == null) throw new IOException("Apitor characteristics not found");
                gatt.setCharacteristicNotification(notify, true);
                final BluetoothGattDescriptor cccd = notify.getDescriptor(CCCD);
                if (cccd != null) {
                    await(new Op() {
                        @Override public boolean start() {
                            return writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        }
                    }, 5000, "enable notifications");
                }
                connected = true;
                try {
                    send(Protocol.authFrame(product));   // до любой команды, иначе робот молчит
                } catch (Exception exc) {
                    throw new IOException(tr("авторизация не прошла: ", "authorization failed: ") + exc.getMessage());
                }
            } catch (InterruptedException e) {
                closeQuietly();
                throw e;
            } catch (SecurityException e) {
                closeQuietly();
                throw new IOException(tr("нет разрешения на Bluetooth", "no Bluetooth permission"));
            } catch (Exception e) {
                closeQuietly();
                throw e;
            }
        }

        private interface Op {
            boolean start();
        }

        private void await(Op op, long timeoutMs, String what) throws Exception {
            synchronized (opLock) {
                CountDownLatch latch = new CountDownLatch(1);
                pending = latch;
                pendingStatus = BluetoothGatt.GATT_SUCCESS;
                boolean ok = false;
                for (int attempt = 0; attempt < 20 && !ok; attempt++) {
                    ok = op.start();
                    if (!ok) Thread.sleep(10);   // стек занят предыдущей операцией
                }
                if (!ok) throw new IOException(what + ": GATT busy");
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new IOException(what + ": timeout");
                if (!connected && closing) throw new IOException("disconnected");
                if (pendingStatus != BluetoothGatt.GATT_SUCCESS) throw new IOException(what + ": status " + pendingStatus);
            }
        }

        private void complete(int status) {
            pendingStatus = status;
            CountDownLatch l = pending;
            if (l != null) l.countDown();
        }

        @SuppressWarnings("deprecation")
        private boolean writeDescriptor(BluetoothGattDescriptor d, byte[] value) {
            if (Build.VERSION.SDK_INT >= 33) return write33(d, value);
            d.setValue(value);
            return gatt.writeDescriptor(d);
        }

        @TargetApi(33)
        private boolean write33(BluetoothGattDescriptor d, byte[] value) {
            return gatt.writeDescriptor(d, value) == 0;
        }

        @SuppressWarnings("deprecation")
        private boolean writeChunk(byte[] chunk) {
            BluetoothGatt g = gatt;
            BluetoothGattCharacteristic c = writeChar;
            if (g == null || c == null) return false;
            int type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            if (Build.VERSION.SDK_INT >= 33) return writeChar33(g, c, chunk, type);
            c.setWriteType(type);
            c.setValue(chunk);
            return g.writeCharacteristic(c);
        }

        @TargetApi(33)
        private static boolean writeChar33(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] chunk, int type) {
            return g.writeCharacteristic(c, chunk, type) == 0;
        }

        @Override public void send(byte[] frame) throws Exception {
            if (!connected) throw new IOException("Not connected.");
            try {
                for (int i = 0; i < frame.length; i += Protocol.MAX_WRITE_CHUNK) {
                    final byte[] chunk = Arrays.copyOfRange(frame, i, Math.min(frame.length, i + Protocol.MAX_WRITE_CHUNK));
                    await(new Op() {
                        @Override public boolean start() {
                            return writeChunk(chunk);
                        }
                    }, 2000, "write");
                }
            } catch (SecurityException e) {
                throw new IOException(tr("нет разрешения на Bluetooth", "no Bluetooth permission"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }

        private void closeQuietly() {
            closing = true;
            connected = false;
            BluetoothGatt g = gatt;
            gatt = null;
            if (g != null) {
                try {
                    g.disconnect();
                    g.close();
                } catch (RuntimeException ignored) {
                }
            }
            complete(-1);
        }

        @Override public void disconnect() {
            closeQuietly();
        }

        // -- обратные вызовы GATT (поток Binder)
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectStatus = status;
                CountDownLatch l = connectLatch;
                if (l != null) l.countDown();
                return;
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                boolean was = connected;
                connected = false;
                connectStatus = status == BluetoothGatt.GATT_SUCCESS ? -1 : status;
                CountDownLatch l = connectLatch;
                if (l != null) l.countDown();
                complete(-1);
                if (!closing) {
                    closing = true;
                    try {
                        g.close();
                    } catch (RuntimeException ignored) {
                    }
                    gatt = null;
                    if (was) listener.onDisconnected(this, tr("разрыв связи, код " + status, "link lost, code " + status));
                }
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            complete(status);
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            complete(status);
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            complete(status);
        }

        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) listener.onNotify(c.getValue());
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            listener.onNotify(value);
        }
    }
}
