package io.github.moranyue.nodhcphostname;

import android.app.Application;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * Holds the LSPosed service binding for the settings UI.
 *
 * <p>With the modern Xposed API the module app itself is never injected, so the
 * only way to reach the framework is through {@link XposedServiceHelper}, which
 * delivers a binder-backed {@link XposedService} once LSPosed is alive.
 */
public class ModuleApp extends Application implements XposedServiceHelper.OnServiceListener {
    private static final String TAG = "NoDhcpHostname";

    private static volatile XposedService sService;
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();

    /** Currently bound service, or {@code null} while LSPosed is unavailable. */
    public static XposedService getService() {
        return sService;
    }

    /** Registers a callback invoked whenever the service binds or dies. */
    public static void addServiceListener(Runnable listener) {
        sListeners.addIfAbsent(listener);
    }

    public static void removeServiceListener(Runnable listener) {
        sListeners.remove(listener);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        XposedServiceHelper.registerListener(this);
    }

    @Override
    public void onServiceBind(XposedService service) {
        sService = service;
        try {
            Log.i(TAG, "LSPosed service bound: " + service.getFrameworkName()
                    + " " + service.getFrameworkVersion());
        } catch (Throwable t) {
            Log.w(TAG, "LSPosed service bound, but reading its metadata failed", t);
        }
        notifyListeners();
    }

    @Override
    public void onServiceDied(XposedService service) {
        if (sService == service) {
            sService = null;
        }
        notifyListeners();
    }

    private static void notifyListeners() {
        for (Runnable listener : sListeners) {
            try {
                listener.run();
            } catch (Throwable t) {
                Log.w(TAG, "Service listener failed", t);
            }
        }
    }
}
