package io.github.moranyue.nodhcphostname;

import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class HookEntry extends XposedModule {
    private static final String TAG = "NoDhcpHostname";

    // Candidate target packages
    private static final String[] TARGET_PACKAGES = {
        "com.android.networkstack",
        "com.google.android.networkstack",
    };

    // Candidate DhcpPacket class names (tried in order)
    private static final String[] DHCP_PACKET_CLASSES = {
        "com.android.networkstack.android.net.dhcp.DhcpPacket",
        "android.net.dhcp.DhcpPacket",
        "com.google.android.networkstack.android.net.dhcp.DhcpPacket",
    };

    // DHCP option codes (RFC 2132)
    private static final int OPT_HOST_NAME = 12;          // Host Name
    private static final int OPT_PARAMETER_REQUEST_LIST = 55;
    private static final int OPT_VENDOR_CLASS_ID = 60;    // Vendor Class Identifier

    /** Cached view of the module's remote preferences; re-resolved while null. */
    private volatile SharedPreferences remotePrefs;
    /** Keeps an unavailable framework from spamming the log on every packet. */
    private volatile boolean remotePrefsWarned;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        log(Log.INFO, TAG, "Module loaded. runtimeApi=" + getApiVersion()
                + ", process=" + param.getProcessName()
                + ", systemServer=" + param.isSystemServer());
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        boolean isTarget = false;
        for (String pkg : TARGET_PACKAGES) {
            if (pkg.equals(param.getPackageName())) {
                isTarget = true;
                break;
            }
        }
        if (!isTarget) return;
        if (!param.isFirstPackage()) return;

        installHooks(param.getDefaultClassLoader(), param.getPackageName());
    }

    /**
     * Called when system server is about to start its critical services.
     *
     * <p>Android 11 ships the in-process NetworkStack ({@code
     * com.android.networkstack.inprocess}, {@code sharedUserId=android.uid.system},
     * {@code android:process="system"}), so the DHCP client runs inside
     * {@code system_server} rather than in a standalone app process. The framework
     * replaces the first {@link #onPackageLoaded} callback of that process with this
     * one, so it never reaches the package-name check above.
     */
    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        installHooks(param.getClassLoader(), "system_server");
    }

    private void installHooks(ClassLoader cl, String source) {
        Class<?> dhcpPacket = null;

        for (String className : DHCP_PACKET_CLASSES) {
            try {
                dhcpPacket = Class.forName(className, false, cl);
                log(Log.INFO, TAG, "Found DhcpPacket class: " + className);
                break;
            } catch (ClassNotFoundException ignored) {
                log(Log.DEBUG, TAG, "Class not found: " + className);
            }
        }

        if (dhcpPacket == null) {
            log(Log.ERROR, TAG, "DhcpPacket class not found in " + source);
            return;
        }

        try {
            hookAddTlvString(dhcpPacket);
            hookAddTlvBytes(dhcpPacket);
            hookAddCommonClientTlvs(dhcpPacket);

            log(Log.INFO, TAG, "Hooks installed in " + source);
            logOption55State();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Failed to install hooks", t);
        }
    }

    /**
     * Logs the option 55 setting once per injection so that "the option is never
     * rewritten" can be told apart from "the profile is still set to the ROM value"
     * by reading the log alone.
     */
    private void logOption55State() {
        SharedPreferences prefs = remotePreferences();
        if (prefs == null) {
            log(Log.WARN, TAG, "Option 55: remote preferences unavailable at injection time");
            return;
        }
        String profile = prefs.getString(Prefs.KEY_PROFILE, Prefs.PROFILE_OFF);
        log(Log.INFO, TAG, "Option 55 profile=" + profile
                + ", appendRequired=" + prefs.getBoolean(Prefs.KEY_APPEND_REQUIRED, true)
                + ", table=" + Prefs.describe(Prefs.tableFor(profile)));
    }

    private void hookAddTlvString(Class<?> dhcpPacket) throws NoSuchMethodException {
        Method method = dhcpPacket.getDeclaredMethod(
                "addTlv",
                ByteBuffer.class,
                byte.class,
                String.class
        );
        method.setAccessible(true);

        hook(method).intercept(chain -> {
            Object optionObj = chain.getArg(1);
            int option = toOptionCode(optionObj);
            if (isBlockedOption(option)) {
                log(Log.INFO, TAG, "Blocked DHCP option " + option + " (" + optionName(option) + ") TLV: String");
                return null; // skip original static void method
            }
            return chain.proceed();
        });
    }

    private void hookAddTlvBytes(Class<?> dhcpPacket) throws NoSuchMethodException {
        Method method = dhcpPacket.getDeclaredMethod(
                "addTlv",
                ByteBuffer.class,
                byte.class,
                byte[].class
        );
        method.setAccessible(true);

        hook(method).intercept(chain -> {
            Object optionObj = chain.getArg(1);
            int option = toOptionCode(optionObj);
            if (isBlockedOption(option)) {
                log(Log.INFO, TAG, "Blocked DHCP option " + option + " (" + optionName(option) + ") TLV: byte[]");
                return null; // skip original static void method
            }
            if (option == OPT_PARAMETER_REQUEST_LIST) {
                byte[] spoofed = spoofParameterRequestList();
                if (spoofed != null) {
                    log(Log.INFO, TAG, "Rewrote DHCP option 55 to " + Prefs.describe(spoofed));
                    Object[] args = {chain.getArg(0), chain.getArg(1), spoofed};
                    return chain.proceed(args);
                }
            }
            return chain.proceed();
        });
    }

    private void hookAddCommonClientTlvs(Class<?> dhcpPacket) throws NoSuchMethodException {
        Method method = dhcpPacket.getDeclaredMethod(
                "addCommonClientTlvs",
                ByteBuffer.class
        );
        method.setAccessible(true);

        hook(method).intercept(chain -> {
            try {
                Object packet = chain.getThisObject();
                if (packet != null) {
                    // Defense in depth: clear the fields the ROM reads when building
                    // the common client TLVs, so nothing is written even if a ROM
                    // serializes option 12/60 without going through addTlv().
                    clearField(dhcpPacket, packet, "mHostName");
                    clearField(dhcpPacket, packet, "mVendorId");
                }
            } catch (Throwable t) {
                log(Log.WARN, TAG, "Failed to clear client TLV fields before addCommonClientTlvs", t);
            }
            return chain.proceed();
        });
    }

    /**
     * Builds the replacement option 55 payload, or {@code null} when the profile
     * keeps the value produced by the ROM.
     *
     * <p>The preferences are read on every call rather than cached here: the
     * framework hands out a live view that is updated in place when the settings
     * screen writes, so re-reading picks up a change without waiting for the
     * module to be reinjected.
     */
    private byte[] spoofParameterRequestList() {
        try {
            SharedPreferences prefs = remotePreferences();
            if (prefs == null) {
                log(Log.DEBUG, TAG, "Option 55 left unchanged: remote preferences unavailable");
                return null;
            }
            String profile = prefs.getString(Prefs.KEY_PROFILE, Prefs.PROFILE_OFF);
            byte[] table = Prefs.tableFor(profile);
            if (table == null) {
                log(Log.DEBUG, TAG, "Option 55 left unchanged: profile is " + profile);
                return null;
            }
            boolean append = prefs.getBoolean(Prefs.KEY_APPEND_REQUIRED, true);
            return append ? Prefs.withRequiredOptions(table) : table;
        } catch (Throwable t) {
            log(Log.WARN, TAG, "Failed to read option 55 settings, keeping the ROM list", t);
            return null;
        }
    }

    private SharedPreferences remotePreferences() {
        SharedPreferences prefs = remotePrefs;
        if (prefs != null) return prefs;
        synchronized (this) {
            if (remotePrefs == null) {
                try {
                    remotePrefs = getRemotePreferences(Prefs.GROUP);
                } catch (Throwable t) {
                    // The binder to the framework can still be missing on the very
                    // first packet after boot, so a failure here is not permanent:
                    // retry on the next call. Option 12/60 blocking does not depend
                    // on preferences and keeps working meanwhile.
                    if (!remotePrefsWarned) {
                        remotePrefsWarned = true;
                        log(Log.WARN, TAG, "Remote preferences are not available yet; "
                                + "option 12/60 blocking still applies, option 55 is skipped", t);
                    }
                }
            }
            return remotePrefs;
        }
    }

    private static Field getDeclaredFieldInHierarchy(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private void clearField(Class<?> dhcpPacket, Object packet, String fieldName) {
        try {
            Field field = getDeclaredFieldInHierarchy(dhcpPacket, fieldName);
            field.set(packet, null);
        } catch (NoSuchFieldException ignored) {
            // Android 11's DhcpPacket has no mVendorId: option 60 is not emitted at all,
            // so there is nothing to clear and no reason to warn on every packet.
            log(Log.DEBUG, TAG, "Field " + fieldName + " does not exist, nothing to clear");
        } catch (Throwable t) {
            log(Log.WARN, TAG, "Failed to clear field " + fieldName, t);
        }
    }

    private int toOptionCode(Object optionObj) {
        if (!(optionObj instanceof Byte)) return -1;
        return ((Byte) optionObj) & 0xff;
    }

    private boolean isBlockedOption(int option) {
        return option == OPT_HOST_NAME || option == OPT_VENDOR_CLASS_ID;
    }

    private String optionName(int option) {
        switch (option) {
            case OPT_HOST_NAME:
                return "Host Name";
            case OPT_VENDOR_CLASS_ID:
                return "Vendor Class Identifier";
            default:
                return "unknown";
        }
    }
}
