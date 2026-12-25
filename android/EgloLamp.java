import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Switches an EGLO connect.z / AwoX "ZM" bulb over Bluetooth LE. MIT license, see LICENSE.
 * Call it from the main thread. One instance = one order: connect, log in, (read the state), send, disconnect.
 * Up to Android 11 it needs BLUETOOTH and BLUETOOTH_ADMIN only: no scan, so no location permission.
 */
final class EgloLamp {

    interface Result {
        void done(boolean ok, boolean lampIsOn);
    }

    private static final int TRIES = 3;
    private static final UUID SERVICE = id("1910"), STATUS = id("1911"), COMMAND = id("1912"), LOGIN = id("1914");

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Context context;
    private final String mac;
    private final int meshId;
    private final byte[] nameXorCode = new byte[16];
    private Boolean wanted;          // null = toggle
    private final Result result;

    private BluetoothGatt gatt;
    private byte[] random, key;
    private int tries, refusals;
    private boolean asking, sent, finished;

    private static UUID id(String end) {
        return UUID.fromString("00010203-0405-0607-0809-0a0b0c0d" + end);
    }

    private EgloLamp(Context c, String mac, int meshId, String meshName, String meshCode, Boolean on, Result r) {
        context = c.getApplicationContext();
        this.mac = mac;
        this.meshId = meshId;
        wanted = on;
        result = r;
        byte[] n = meshName.getBytes(StandardCharsets.UTF_8), p = meshCode.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 16; i++)
            nameXorCode[i] = (byte) ((i < n.length ? n[i] : 0) ^ (i < p.length ? p[i] : 0));
    }

    /** on: true, false, or null to toggle. */
    static void send(Context c, String mac, int meshId, String meshName, String meshCode, Boolean on, Result r) {
        new EgloLamp(c, mac, meshId, meshName, meshCode, on, r).connect();
    }

    private void connect() {
        tries++;
        refusals = 0;
        asking = sent = false;
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            finish(false);
            return;
        }
        h.postDelayed(timeout, 7_000);
        gatt = a.getRemoteDevice(mac).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) retry();
    }

    private final Runnable timeout = this::retry;

    private void retry() {
        close();
        if (tries >= TRIES) finish(false);
        else h.postDelayed(this::connect, 600);
    }

    private void finish(boolean ok) {
        if (finished) return;
        finished = true;
        close();
        result.done(ok, ok && wanted);
    }

    /** The lamp takes one connection at a time: always let it go, or the phone app cannot reach it. */
    private void close() {
        h.removeCallbacks(timeout);
        final BluetoothGatt g = gatt;
        gatt = null;
        if (g == null) return;
        g.disconnect();
        h.postDelayed(g::close, 400);
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            h.post(() -> {
                if (g != gatt) return;
                if (state != BluetoothProfile.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS
                        || !g.discoverServices()) retry();
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            h.post(() -> {
                if (g != gatt) return;
                BluetoothGattCharacteristic s = characteristic(STATUS);
                if (s == null) {
                    retry();
                    return;
                }
                g.setCharacteristicNotification(s, true);   // no 0x2902 descriptor on this lamp: this is enough
                login();
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            final UUID u = c.getUuid();
            h.post(() -> {
                if (g != gatt) return;
                if (LOGIN.equals(u)) {
                    write(STATUS, new byte[]{1});
                } else if (STATUS.equals(u)) {
                    h.postDelayed(() -> {
                        if (g == gatt && !g.readCharacteristic(characteristic(LOGIN))) retry();
                    }, 200);
                } else if (status != BluetoothGatt.GATT_SUCCESS) {
                    retry();
                } else if (sent) {
                    h.postDelayed(() -> {
                        if (g == gatt) finish(true);
                    }, 300);
                }   // else: the state question was sent, the answer comes as a notification
            });
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            final byte[] v = c.getValue() == null ? new byte[0] : c.getValue().clone();
            h.post(() -> {
                if (g != gatt) return;
                if (v.length < 9 || v[0] != 0x0D) {   // the lamp may refuse every other login: ask again
                    if (++refusals > 2) retry();
                    else h.postDelayed(() -> {
                        if (g == gatt) login();
                    }, 150);
                    return;
                }
                byte[] both = new byte[16];
                System.arraycopy(random, 0, both, 0, 8);
                System.arraycopy(v, 1, both, 8, 8);
                key = aes(nameXorCode, both, Cipher.ENCRYPT_MODE);
                if (wanted != null) {
                    power();
                } else {
                    asking = true;
                    send(0x02, new byte[]{0x0A, (byte) meshId, (byte) (meshId >> 8)});   // little-endian here
                }
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            final byte[] v = c.getValue() == null ? new byte[0] : c.getValue().clone();
            h.post(() -> {
                if (g != gatt || !asking || v.length < 17) return;
                if (v[0] != (byte) 0x80) return;   // an empty acknowledgement (0x0B) comes before the state (0x80)
                byte[] b = new byte[16];
                System.arraycopy(v, 1, b, 0, 16);
                b = aes(key, b, Cipher.DECRYPT_MODE);
                if (((b[0] & 0xFF) | (b[1] & 0xFF) << 8) != meshId) return;
                asking = false;
                wanted = (b[12] & 1) == 0;
                h.postDelayed(() -> {   // the lamp drops messages sent too close together
                    if (g == gatt) power();
                }, 350);
            });
        }
    };

    private void login() {
        random = new byte[8];
        new SecureRandom().nextBytes(random);
        byte[] p = new byte[17];
        p[0] = 0x0C;
        System.arraycopy(random, 0, p, 1, 8);
        System.arraycopy(aes(random, nameXorCode, Cipher.ENCRYPT_MODE), 0, p, 9, 8);
        write(LOGIN, p);
    }

    private void power() {
        sent = true;
        send(0x00, new byte[]{(byte) (meshId >> 8), (byte) meshId, 1, 6, 0, (byte) (wanted ? 1 : 0)});   // big-endian here
    }

    /** type, then encrypted: CRC-8, length, content, zeros up to 16 bytes. */
    private void send(int type, byte[] content) {
        byte[] b = new byte[16];
        b[1] = (byte) content.length;
        System.arraycopy(content, 0, b, 2, content.length);
        int crc = 0;
        for (int i = 1; i < 2 + content.length; i++) {
            crc ^= b[i] & 0xFF;
            for (int n = 0; n < 8; n++) crc = (crc & 1) != 0 ? (crc >> 1) ^ 0x6C : crc >> 1;
        }
        b[0] = (byte) crc;
        byte[] p = new byte[17];
        p[0] = (byte) type;
        System.arraycopy(aes(key, b, Cipher.ENCRYPT_MODE), 0, p, 1, 16);
        write(COMMAND, p);
    }

    private BluetoothGattCharacteristic characteristic(UUID u) {
        BluetoothGattService s = gatt == null ? null : gatt.getService(SERVICE);
        return s == null ? null : s.getCharacteristic(u);
    }

    private void write(UUID u, byte[] v) {
        BluetoothGattCharacteristic c = characteristic(u);
        if (c != null) {
            c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            c.setValue(v);
            if (gatt.writeCharacteristic(c)) return;
        }
        retry();
    }

    /** AES-128-ECB with key, input and output byte-reversed. */
    private static byte[] aes(byte[] key, byte[] block, int mode) {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
            c.init(mode, new SecretKeySpec(reverse(key), "AES"));
            return reverse(c.doFinal(reverse(block)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] reverse(byte[] b) {
        byte[] r = new byte[16];
        for (int i = 0; i < b.length && i < 16; i++) r[15 - i] = b[i];
        return r;
    }
}
