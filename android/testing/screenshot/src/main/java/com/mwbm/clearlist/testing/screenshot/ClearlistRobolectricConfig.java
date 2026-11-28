package com.mwbm.clearlist.testing.screenshot;

import org.robolectric.annotation.Config;
import org.robolectric.pluginapi.config.GlobalConfigProvider;

/**
 * The configuration every Robolectric test of the project starts from (found through {@code META-INF/services}; a test's
 * own {@code @Config} adds to it, and its shadows join these). It adds {@link SerializedSQLiteConnection}, which keeps
 * two cursor windows from being inflated at once: on macOS that leaves every thread with SIGSEGV blocked, and the JVM
 * then hangs at the next implicit null check.
 */
public final class ClearlistRobolectricConfig implements GlobalConfigProvider {
    @Override
    public Config get() {
        return new Config.Builder().setShadows(SerializedSQLiteConnection.class).build();
    }
}
