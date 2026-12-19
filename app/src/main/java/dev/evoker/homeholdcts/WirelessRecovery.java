// SPDX-License-Identifier: GPL-3.0-only
package dev.evoker.homeholdcts;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.*;
import android.net.nsd.*;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import io.github.muntashirakon.adb.AdbStream;

/** Lives in the existing :watcher process, outside adbd's cgroup. All state belongs to main. */
final class WirelessRecovery {
    private static final String TAG = "ColorGoogleRecovery";
    private static final String PREF_AUTO_WIFI_ADB = "auto_toggle_wifi_adb";
    private static WirelessRecovery instance;
    static synchronized WirelessRecovery get(Context context) {
        if (instance == null) instance = new WirelessRecovery(context.getApplicationContext());
        return instance;
    }
    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final RecoveryAttempts retries = new RecoveryAttempts();
    private final NsdManager nsd;
    private volatile String status = "Not enabled";
    private volatile boolean busy;
    private boolean running, registered, pairingMode, weEnabledWifiAdb, selfProvisionPending;
    private long lastAutoWifiAdbAttemptElapsed;
    private String lastEnvironment = "";
    private volatile int generation;
    private int port;
    private NsdManager.DiscoveryListener discovery;
    private final Runnable retry = this::evaluate;
    private final Runnable disableTempWifiAdb = this::disableTempWifiAdbNow;
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { main.post(() -> { retries.reset(); evaluate(); }); }
        @Override public void onLost(Network n) { main.post(WirelessRecovery.this::evaluate); }
    };
    private final ContentObserver adbSetting = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { retries.reset(); evaluate(); }
    };
    private final ContentObserver voiceServiceSetting = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { ensureVoiceInteractionService(); }
    };

    private WirelessRecovery(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("wireless_recovery", 0);
        nsd = context.getSystemService(NsdManager.class);
    }

    private void disableTempWifiAdbNow() {
        if (!weEnabledWifiAdb) return;
        weEnabledWifiAdb = false;
        if (!hasWriteSecureSettings()) return;
        try {
            Settings.Global.putInt(context.getContentResolver(), "adb_wifi_enabled", 0);
            Log.i(TAG, "Disabled temporary wireless debugging");
            AgentDiagnostics.app(context, "RECOVERY_AUTO_WIFI_ADB off");
        } catch (Throwable t) {
            Log.w(TAG, "Failed to disable temporary wireless debugging", t);
            AgentDiagnostics.app(context, "RECOVERY_AUTO_WIFI_ADB off_failed=" + t.getClass().getSimpleName());
        }
    }

    private boolean hasWriteSecureSettings() {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasReadLogs() {
        return context.checkSelfPermission(Manifest.permission.READ_LOGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean autoToggleWifiAdbEnabled() {
        return prefs.getBoolean(PREF_AUTO_WIFI_ADB, true);
    }

    /**
     * ColorOS CN clears Settings.Secure.voice_interaction_service on reboot even when
     * Settings.Secure.assistant remains Google. Restore it automatically when granted
     * WRITE_SECURE_SETTINGS so Gemini voice sessions work right after boot.
     */
    private void ensureVoiceInteractionService() {
        if (!hasWriteSecureSettings()) return;
        try {
            String assistant = Settings.Secure.getString(context.getContentResolver(), "assistant");
            String vis = Settings.Secure.getString(context.getContentResolver(), "voice_interaction_service");
            if (assistant != null && !assistant.isEmpty() && (vis == null || vis.isEmpty())) {
                Settings.Secure.putString(context.getContentResolver(), "voice_interaction_service", assistant);
                Log.i(TAG, "Restored voice_interaction_service=" + assistant);
                AgentDiagnostics.app(context, "RESTORE_VIS " + assistant);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to restore voice_interaction_service", t);
        }
    }

    Bundle command(String method, Bundle data) {
        if (!"status".equals(method)) {
            Bundle copy = new Bundle(data);
            main.post(() -> {
                switch (method) {
                    case "enable":
                        prefs.edit().putBoolean("enabled", copy.getBoolean("enabled")).apply();
                        cancelAttempt(); retries.reset(); evaluate(); break;
                    case "set_auto_wifi_adb":
                        prefs.edit().putBoolean(PREF_AUTO_WIFI_ADB, copy.getBoolean("enabled", true)).apply();
                        evaluate(); break;
                    case "retry": retries.reset(); evaluate(); break;
                    case "self_provision":
                        requestSelfProvision(); break;
                    case "prepare_pair":
                        if (busy) break;
                        selfProvisionPending = false;
                        stopDiscovery(); pairingMode = true;
                        final int pairingGeneration = ++generation;
                        setStatus("Open Wireless debugging, choose Pair device with pairing code, then reply to the notification with the 6-digit code.");
                        startDiscovery();
                        main.postDelayed(() -> {
                            if (generation == pairingGeneration && pairingMode && !busy) { pairingMode = false; stopDiscovery(); WirelessPairingReceiver.clear(context); evaluate(); }
                        }, 300000);
                        break;
                    case "pair": pair(copy.getInt("port"), copy.getString("code", "")); break;
                    case "forget":
                        if (busy) { setStatus("An operation is still running. Wait before removing pairing."); break; }
                        prefs.edit().putBoolean("enabled", false).putBoolean("paired", false).apply();
                        cancelAttempt(); WirelessAdbIdentity.forget(context); evaluate(); break;
                    default: setStatus("Unsupported operation");
                }
            });
        }
        Bundle out = new Bundle();
        out.putBoolean("enabled", prefs.getBoolean("enabled", false));
        out.putBoolean("paired", prefs.getBoolean("paired", false));
        out.putBoolean("busy", busy);
        out.putBoolean("writeSecureSettings", hasWriteSecureSettings());
        out.putBoolean("autoToggleWifiAdb", autoToggleWifiAdbEnabled());
        out.putBoolean("bootListener", BootNotificationListener.isEnabled(context));
        out.putString("status", status);
        out.putInt("recoveries", prefs.getInt("recoveries", 0));
        return out;
    }

    void watcherRunning(boolean value) {
        main.post(() -> { running = value; if (!value) cancelAttempt(); evaluate(); });
    }
    void agentChanged() { main.post(this::evaluate); }
    private boolean online() {
        IDesktopSearchAgent agent = WakeLogBridge.agent;
        return agent != null && agent.asBinder().isBinderAlive();
    }
    private void setStatus(String value) {
        if (!value.equals(status)) { status = value; Log.i(TAG, value); AgentDiagnostics.app(context, "RECOVERY_STATUS " + value); }
    }
    private void observe(boolean enabled) {
        if (enabled == registered) return;
        registered = enabled;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        if (enabled) {
            cm.registerDefaultNetworkCallback(network);
            context.getContentResolver().registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, adbSetting);
            context.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("voice_interaction_service"), false, voiceServiceSetting);
        } else {
            cm.unregisterNetworkCallback(network);
            context.getContentResolver().unregisterContentObserver(adbSetting);
            context.getContentResolver().unregisterContentObserver(voiceServiceSetting);
        }
    }

    private void requestSelfProvision() {
        if (busy) return;
        if (!prefs.getBoolean("paired", false)) {
            setStatus("Pair with wireless debugging first, then tap Self-provision again.");
            return;
        }
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
        boolean wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        if (!wifi) {
            setStatus("Connect to Wi-Fi first for local wireless ADB self-provisioning.");
            return;
        }
        boolean wireless = Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 1;
        if (!wireless) {
            if (hasWriteSecureSettings()) {
                try {
                    weEnabledWifiAdb = true;
                    main.removeCallbacks(disableTempWifiAdb);
                    Settings.Global.putInt(context.getContentResolver(), "adb_wifi_enabled", 1);
                    main.postDelayed(disableTempWifiAdb, 25000L);
                    AgentDiagnostics.app(context, "RECOVERY_AUTO_WIFI_ADB on");
                } catch (Throwable t) {
                    weEnabledWifiAdb = false;
                    setStatus("Turn on Wireless debugging in Developer options, then tap Self-provision again.");
                    return;
                }
            } else {
                setStatus("Turn on Wireless debugging (and temporarily 'Disable system optimization') in Developer options, then tap Self-provision again.");
                return;
            }
        }
        selfProvisionPending = true;
        final int token = ++generation;
        if (discovery == null) startDiscovery();
        if (port != 0) {
            selfProvisionPending = false;
            runSelfProvision(port);
            return;
        }
        setStatus("Discovering local wireless ADB for ColorOS 17 self-provisioning…");
        main.postDelayed(() -> {
            if (generation == token && selfProvisionPending && !busy) {
                selfProvisionPending = false;
                setStatus("Could not find local wireless ADB port. Confirm Wireless debugging is on and try again.");
                evaluate();
            }
        }, 10000L);
    }

    private void evaluate() {
        main.removeCallbacks(retry);
        if (pairingMode) return;
        boolean enabled = prefs.getBoolean("enabled", false);
        observe(running || selfProvisionPending);
        if (running) ensureVoiceInteractionService();
        boolean wireless = Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 1;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
        boolean wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        String environment = "wifi=" + wifi + " wirelessDebugging=" + wireless;
        if (!environment.equals(lastEnvironment)) { lastEnvironment = environment; AgentDiagnostics.app(context, "NETWORK " + environment); }
        if (busy) return;
        if (selfProvisionPending) {
            if (!wifi || !wireless) return;
            if (discovery == null) startDiscovery();
            if (port != 0) {
                selfProvisionPending = false;
                runSelfProvision(port);
            }
            return;
        }
        if (!enabled || !running) {
            stopDiscovery(); setStatus(!enabled ? "Automatic recovery disabled" : "Main service stopped; automatic activation is disabled"); return;
        }
        if (!prefs.getBoolean("paired", false)) { stopDiscovery(); setStatus("Pair with wireless debugging first"); return; }
        if (online()) {
            retries.reset(); stopDiscovery();
            if (weEnabledWifiAdb) {
                main.removeCallbacks(disableTempWifiAdb);
                boolean usbAdb = Settings.Global.getInt(context.getContentResolver(), "adb_enabled", 0) == 1;
                if (usbAdb) {
                    main.postDelayed(disableTempWifiAdb, 1500L);
                } else {
                    weEnabledWifiAdb = false;
                }
            }
            setStatus(wireless && wifi ? "Agent connected · Wireless recovery conditions available"
                    : "Agent connected · " + (hasWriteSecureSettings() && autoToggleWifiAdbEnabled()
                            ? "Auto wireless recovery ready (WRITE_SECURE_SETTINGS)"
                            : "Cannot recover after exit: " + (!wireless ? "wireless debugging is off" : "Wi-Fi is unavailable")));
            return;
        }
        if (!wifi) {
            stopDiscovery(); setStatus("Waiting for Wi-Fi; local wireless debugging is unavailable"); return;
        }
        if (!wireless) {
            if (hasWriteSecureSettings() && autoToggleWifiAdbEnabled() && !retries.exhausted()) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastAutoWifiAdbAttemptElapsed >= 30000L) {
                    lastAutoWifiAdbAttemptElapsed = now;
                    try {
                        weEnabledWifiAdb = true;
                        main.removeCallbacks(disableTempWifiAdb);
                        Settings.Global.putInt(context.getContentResolver(), "adb_wifi_enabled", 1);
                        main.postDelayed(disableTempWifiAdb, 25000L);
                        AgentDiagnostics.app(context, "RECOVERY_AUTO_WIFI_ADB on");
                        setStatus("Agent stopped; enabling wireless debugging temporarily…");
                        main.postDelayed(retry, 1500L);
                        return;
                    } catch (Throwable t) {
                        weEnabledWifiAdb = false;
                        Log.w(TAG, "Failed to enable wireless debugging", t);
                        AgentDiagnostics.app(context, "RECOVERY_AUTO_WIFI_ADB on_failed=" + t.getClass().getSimpleName());
                    }
                } else if (weEnabledWifiAdb) {
                    setStatus("Waiting for wireless debugging to come online…");
                    return;
                }
            }
            stopDiscovery(); setStatus("Agent stopped; enable system wireless debugging"); return;
        }
        if (discovery == null) startDiscovery();
        if (port == 0) { setStatus("Discovering local wireless ADB; keep wireless debugging enabled"); return; }
        if (retries.exhausted()) { setStatus("Recovery failed 3 times. Check pairing, then tap Retry recovery."); return; }
        if (!retries.begin(SystemClock.elapsedRealtime())) {
            main.postDelayed(retry, retries.delay(SystemClock.elapsedRealtime())); return;
        }
        restore(port);
    }

    private void startDiscovery() {
        final boolean forPairing = pairingMode;
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStopDiscoveryFailed(String type, int error) { Log.w(TAG, "Discovery stop " + error); }
            @Override public void onStartDiscoveryFailed(String type, int error) {
                main.post(() -> { if (discovery == this) { discovery = null; setStatus("Wireless ADB discovery failed: " + error + "; please retry"); } });
            }
            @Override public void onServiceLost(NsdServiceInfo service) { }
            @Override public void onServiceFound(NsdServiceInfo service) {
                final NsdManager.DiscoveryListener owner = this;
                nsd.resolveService(service, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo info, int error) { Log.w(TAG, "ADB resolve " + error); }
                    @Override public void onServiceResolved(NsdServiceInfo info) {
                        main.post(() -> {
                            if (discovery != owner) return;
                            try {
                                // Never connect to another computer/phone discovered on the LAN.
                                if (info.getHost() == null || (!info.getHost().isLoopbackAddress()
                                        && NetworkInterface.getByInetAddress(info.getHost()) == null)) return;
                                if (forPairing) {
                                    port = info.getPort();
                                    WirelessPairingReceiver.show(context, port);
                                    setStatus("Local pairing window found. Enter its code in the ColorGoogle notification.");
                                } else { port = info.getPort(); retries.endpoint(port); evaluate(); }
                            } catch (Exception e) { setStatus("Unable to verify the local ADB address"); }
                        });
                    }
                });
            }
        };
        discovery = listener;
        nsd.discoverServices(forPairing ? "_adb-tls-pairing._tcp." : "_adb-tls-connect._tcp.", NsdManager.PROTOCOL_DNS_SD, listener);
    }
    private void stopDiscovery() {
        NsdManager.DiscoveryListener old = discovery;
        discovery = null; port = 0;
        if (old != null) {
            try { nsd.stopServiceDiscovery(old); } catch (IllegalArgumentException e) { Log.w(TAG, "Discovery already stopped"); }
        }
    }
    private void cancelAttempt() {
        generation++; pairingMode = false; selfProvisionPending = false; main.removeCallbacks(retry); stopDiscovery();
        if (weEnabledWifiAdb) { main.removeCallbacks(disableTempWifiAdb); disableTempWifiAdbNow(); }
        WirelessPairingReceiver.clear(context);
        // Do not block the UI waiting for a worker's connect lock. Socket IO has fixed timeouts.
    }
    private void pair(int pairingPort, String code) {
        if (busy) return;
        if (pairingPort < 1 || pairingPort > 65535 || !code.matches("[0-9]{6}")) {
            setStatus("Enter the current pairing port and 6-digit code"); return;
        }
        if (!pairingMode || port != pairingPort) { setStatus("Pairing window changed. Start pairing again."); return; }
        busy = true; int token = ++generation;
        pairingMode = false; stopDiscovery(); WirelessPairingReceiver.clear(context);
        setStatus("Pairing with local wireless debugging…");
        io.execute(() -> {
            String failure = null;
            try (WirelessAdbIdentity identity = new WirelessAdbIdentity(context)) {
                identity.pair("127.0.0.1", pairingPort, code);
            } catch (Exception e) { failure = e.getClass().getSimpleName(); Log.w(TAG, "Local pairing failed", e); }
            final String result = failure;
            main.post(() -> {
                busy = false;
                if (token != generation) { evaluate(); return; }
                if (result != null) { setStatus("Pairing failed: " + result + "; reopen the pairing window and try again"); return; }
                prefs.edit().putBoolean("paired", true).apply(); retries.reset();
                setStatus("Local pairing successful"); evaluate();
            });
        });
    }

    private String buildSelfProvisionScript() {
        String pkg = context.getPackageName();
        String listener = pkg + "/" + BootNotificationListener.class.getName();
        String assistant = SetupCommands.GOOGLE_ASSISTANT_SERVICE;
        return "pm grant " + pkg + " android.permission.READ_LOGS 2>&1 || true; "
                + "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS 2>&1 || true; "
                + "cmd appops set " + pkg + " SYSTEM_ALERT_WINDOW allow 2>&1 || true; "
                + "cmd notification allow_listener " + listener + " 2>&1 || true; "
                + "settings --user 0 put secure assistant " + assistant + " 2>&1 || true; "
                + "settings --user 0 put secure voice_interaction_service " + assistant + " 2>&1 || true; "
                + "settings put global adb_allowed_connection_time 0 2>&1 || true; "
                + "dumpsys deviceidle whitelist +" + pkg + " 2>&1 || true; "
                + "dumpsys deviceidle whitelist +" + SetupCommands.GOOGLE + " 2>&1 || true; "
                + "dumpsys deviceidle whitelist +" + SetupCommands.GEMINI + " 2>&1 || true; "
                + "dumpsys deviceidle whitelist +" + SetupCommands.GSF + " 2>&1 || true; "
                + "dumpsys deviceidle whitelist +" + SetupCommands.GMS + " 2>&1 || true; "
                + "pm disable-user --user 0 " + SetupCommands.SPEECH_ASSIST + " 2>&1 || true; "
                + "pm disable-user --user 0 " + SetupCommands.COLOR_DIRECT + " 2>&1 || true; "
                + "echo SELF_PROVISION_DONE";
    }

    private void runSelfProvision(int connectPort) {
        busy = true; final int token = ++generation;
        setStatus("Running ColorOS 17 self-provision over local wireless ADB…");
        io.execute(() -> {
            String failure = null;
            try (WirelessAdbIdentity identity = new WirelessAdbIdentity(context)) {
                if (!identity.connect("127.0.0.1", connectPort)) throw new java.io.IOException("ADB connection rejected");
                try (AdbStream stream = identity.openStream("shell:" + buildSelfProvisionScript())) {
                    byte[] buffer = new byte[4096]; int count, total = 0;
                    while ((count = stream.read(buffer, 0, buffer.length)) >= 0) {
                        total += count;
                        if (total > 65536) break;
                        Log.i(TAG, "SelfProvision: " + new String(buffer, 0, count, StandardCharsets.UTF_8).trim());
                    }
                }
                if (!online() && RunIntent.localEnabled(context)) {
                    try (AdbStream stream = identity.openStream("shell:" + DesktopSearchActivation.START_SCRIPT)) {
                        byte[] buffer = new byte[4096]; int count, total = 0;
                        while ((count = stream.read(buffer, 0, buffer.length)) >= 0) {
                            total += count;
                            if (total > 65536) break;
                        }
                    }
                }
            } catch (Exception e) {
                failure = e.getClass().getSimpleName();
                Log.w(TAG, "Self-provision failed", e);
            } finally {
                final String result = failure;
                main.post(() -> {
                    busy = false;
                    if (token != generation) { evaluate(); return; }
                    if (result != null) {
                        setStatus("Self-provision failed: " + result + ". Check wireless debugging and pairing.");
                        return;
                    }
                    boolean readLogs = hasReadLogs();
                    boolean writeSecure = hasWriteSecureSettings();
                    boolean listenerOk = BootNotificationListener.isEnabled(context);
                    if (readLogs && writeSecure) {
                        AgentDiagnostics.app(context, "SELF_PROVISION ok listener=" + listenerOk);
                        setStatus("ColorOS 17 self-provision complete! READ_LOGS + WRITE_SECURE_SETTINGS"
                                + (listenerOk ? " + Boot listener" : "")
                                + " active. Turn OFF 'Disable system optimization' and Wireless debugging (keep USB debugging on).");
                        if (weEnabledWifiAdb && Settings.Global.getInt(context.getContentResolver(), "adb_enabled", 0) == 1) {
                            main.removeCallbacks(disableTempWifiAdb);
                            main.postDelayed(disableTempWifiAdb, 1500L);
                        }
                    } else {
                        AgentDiagnostics.app(context, "SELF_PROVISION blocked readLogs=" + readLogs + " writeSecure=" + writeSecure);
                        setStatus("Permission grant blocked by ColorOS. Temporarily turn ON 'Disable system optimization' in Developer options, tap Self-provision again, then turn it back off.");
                    }
                });
            }
        });
    }

    private void restore(int connectPort) {
        busy = true; final int token = ++generation;
        setStatus("Agent stopped; reactivating automatically…");
        io.execute(() -> {
            String failure = null;
            try (WirelessAdbIdentity identity = new WirelessAdbIdentity(context)) {
                if (!identity.connect("127.0.0.1", connectPort)) throw new java.io.IOException("ADB connection rejected");
                if (token != generation || online() || !RunIntent.localEnabled(context)) return;
                try (AdbStream stream = identity.openStream("shell:" + DesktopSearchActivation.START_SCRIPT)) {
                    byte[] buffer = new byte[4096]; int count, total = 0;
                    while ((count = stream.read(buffer, 0, buffer.length)) >= 0) {
                        total += count;
                        if (total > 65536) throw new java.io.IOException("Unexpected activation output");
                        Log.i(TAG, "Activation: " + new String(buffer, 0, count, StandardCharsets.UTF_8).trim());
                    }
                }
            } catch (Exception e) { failure = e.getClass().getSimpleName(); Log.w(TAG, "Local ADB activation failed", e); }
            finally {
                final String result = failure;
                main.post(() -> {
                    busy = false;
                    if (token != generation) { evaluate(); return; }
                    if (online()) {
                        prefs.edit().putInt("recoveries", prefs.getInt("recoveries", 0) + 1).apply();
                        Log.i(TAG, "RECOVERY_ATTACHED generation=" + token);
                        evaluate();
                    } else {
                        setStatus("Local ADB activation did not complete" + (result == null ? "" : ": " + result));
                        main.postDelayed(retry, Math.max(3000, retries.delay(SystemClock.elapsedRealtime())));
                    }
                });
            }
        });
    }
}
