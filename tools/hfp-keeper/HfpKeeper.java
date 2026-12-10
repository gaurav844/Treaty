import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.lang.reflect.Method;

/**
 * Keeps the watch's Bluetooth hands-free (HFP client) link to the iPhone connected, so every iPhone call (incoming
 * and outgoing) runs through Samsung's call screen with audio on the watch. Neither iOS nor the watch reconnects that
 * link after a drop, and an app can't (BluetoothHeadsetClient needs BLUETOOTH_PRIVILEGED), but adb's shell user can.
 *
 * Runs under app_process as the shell user, started by tools/watch-calls-helper.sh; keeps running after adb
 * disconnects, until the watch reboots. Commands:
 *   HfpKeeper <iPhone address> keep | state | connect | disconnect | policy <100|0>
 */
public class HfpKeeper {
    static final String TAG = "TetherHfp";
    static final int HEADSET_CLIENT = 16; // BluetoothProfile.HEADSET_CLIENT (hidden)
    static final long TICK_MS = 15_000; // while hands-free is up
    static final long FAST_TICK_MS = 3_000; // while down: notice the iPhone coming back within a few seconds
    static final long BACKOFF_MS = 60_000;
    static final int POLICY_ALLOWED = 100;

    static BluetoothAdapter adapter;
    static BluetoothDevice phone;
    static Context ctx;
    static Handler handler;
    static volatile BluetoothProfile proxy;
    static boolean requested;
    static int lastState = -1;
    static int failedAttempts;
    static long lastAttemptMs;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) { out("usage: HfpKeeper <address> keep|state|connect|disconnect|policy <n>"); return; }
        Looper.prepareMainLooper();
        // app_process skips the app startup that registers Bluetooth's service manager; do it here.
        Class<?> bsm = Class.forName("android.os.BluetoothServiceManager");
        Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
            .getMethod("setBluetoothServiceManager", bsm).invoke(null, bsm.getConstructor().newInstance());
        Object at = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        Context sys = (Context) at.getClass().getMethod("getSystemContext").invoke(at);
        ctx = sys.createPackageContext("com.android.shell", 0);
        BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
        adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null) adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { out("no Bluetooth adapter"); System.exit(3); }
        phone = adapter.getRemoteDevice(args[0]);
        handler = new Handler(Looper.getMainLooper());

        if (args[1].equals("keep")) {
            out("keeper started for " + mask(args[0]));
            handler.post(HfpKeeper::tick);
        } else {
            handler.postDelayed(() -> { out("timeout waiting for the HEADSET_CLIENT proxy"); System.exit(2); }, 5000);
            requestProxy(() -> {
                try { command(args); } catch (Throwable t) { out("error: " + t + (t.getCause() != null ? " / " + t.getCause() : "")); }
                System.exit(0);
            });
        }
        Looper.loop();
    }

    static void requestProxy(Runnable then) {
        requested = adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile p) {
                proxy = p;
                if (then != null) then.run();
            }
            @Override public void onServiceDisconnected(int profile) {
                proxy = null;
                requested = false;
            }
        }, HEADSET_CLIENT);
    }

    /** keep mode: reconnect whenever the link is down while the iPhone is reachable (connected over LE or Classic). */
    static void tick() {
        long next = FAST_TICK_MS;
        try {
            if (!adapter.isEnabled()) {
                lastState = -1;
            } else if (proxy == null) {
                if (!requested) requestProxy(null);
            } else {
                int state = proxy.getConnectionState(phone);
                if (state != lastState) { out("hands-free state " + stateName(lastState) + " -> " + stateName(state)); lastState = state; }
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    failedAttempts = 0;
                    next = TICK_MS;
                } else if (state != BluetoothProfile.STATE_DISCONNECTED) {
                    // connecting/disconnecting: check again soon
                } else if (!reachable()) {
                    failedAttempts = 0; // away: a fresh start when the iPhone comes back
                } else if (failedAttempts >= 5 && System.currentTimeMillis() - lastAttemptMs < BACKOFF_MS) {
                    // the iPhone keeps refusing: retry once a minute
                } else {
                    ensureAllowed();
                    boolean ok = (Boolean) proxy.getClass().getMethod("connect", BluetoothDevice.class).invoke(proxy, phone);
                    failedAttempts++;
                    lastAttemptMs = System.currentTimeMillis();
                    out("iPhone reachable, hands-free down: connect -> " + ok + " (attempt " + failedAttempts + ")");
                }
            }
        } catch (Throwable t) {
            out("tick error: " + t + (t.getCause() != null ? " / " + t.getCause() : ""));
            proxy = null;
            requested = false;
        }
        handler.postDelayed(HfpKeeper::tick, next);
    }

    static boolean reachable() throws Exception {
        return (Boolean) BluetoothDevice.class.getMethod("isConnected").invoke(phone);
    }

    static void ensureAllowed() throws Exception {
        Method get = proxy.getClass().getMethod("getConnectionPolicy", BluetoothDevice.class);
        if ((Integer) get.invoke(proxy, phone) != POLICY_ALLOWED) {
            proxy.getClass().getMethod("setConnectionPolicy", BluetoothDevice.class, int.class).invoke(proxy, phone, POLICY_ALLOWED);
            out("hands-free policy set to allowed");
        }
    }

    static void command(String[] args) throws Exception {
        Class<?> c = proxy.getClass();
        switch (args[1]) {
            case "state": break;
            case "connect": out("connect -> " + c.getMethod("connect", BluetoothDevice.class).invoke(proxy, phone)); break;
            case "disconnect": out("disconnect -> " + c.getMethod("disconnect", BluetoothDevice.class).invoke(proxy, phone)); break;
            case "policy":
                out("setConnectionPolicy(" + args[2] + ") -> " + c.getMethod("setConnectionPolicy", BluetoothDevice.class, int.class)
                    .invoke(proxy, phone, Integer.parseInt(args[2])));
                break;
            default: out("unknown command " + args[1]);
        }
        out("hands-free=" + stateName(proxy.getConnectionState(phone))
            + " policy=" + c.getMethod("getConnectionPolicy", BluetoothDevice.class).invoke(proxy, phone)
            + " iPhoneReachable=" + reachable());
    }

    static String stateName(int s) {
        switch (s) {
            case BluetoothProfile.STATE_DISCONNECTED: return "disconnected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            default: return "unknown";
        }
    }

    static String mask(String a) { return "XX:XX:XX:XX" + a.substring(Math.max(0, a.length() - 6)); }

    static void out(String msg) {
        Log.i(TAG, msg);
        System.out.println(msg);
    }
}
