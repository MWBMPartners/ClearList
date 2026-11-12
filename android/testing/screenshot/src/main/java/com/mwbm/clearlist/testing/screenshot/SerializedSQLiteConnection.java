package com.mwbm.clearlist.testing.screenshot;

import static org.robolectric.util.reflector.Reflector.reflector;

import android.database.CursorWindow;
import android.os.CancellationSignal;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowNativeSQLiteConnection;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;

/**
 * Robolectric's native SQLite, with one cursor window filled at a time in the whole test JVM.
 *
 * <p>Filling a query's {@code CursorWindow} past its inline buffer inflates it into an ashmem region, which
 * Robolectric's macOS native runtime makes with libc's {@code tmpfile()} ({@code ashmem_create_region}). macOS's
 * {@code tmpfile()} blocks every signal around its work with {@code sigprocmask()} and then restores the mask it saved,
 * but on macOS {@code sigprocmask()} sets the mask of every thread in the process, not only the caller's. So when two
 * threads inflate a window at once (Room's queries run on several dispatcher threads), the second saves the
 * all-blocked mask the first set, restores it after the first restored the real one, and leaves every thread of the
 * JVM with SIGSEGV and SIGBUS blocked. HotSpot's compiled code takes an implicit null check's fault as an ordinary
 * branch, and with those signals blocked the kernel restarts the faulting instruction forever: the thread spins at
 * 100% CPU (mostly system time) without ever reaching a safepoint, every other thread stops at the one waiting for it,
 * and the test run hangs where it happens to be, with no stack an attach can read. {@code :app}'s unit tests hung so
 * for hours, inside WidgetFlowTest (an interposed {@code sigprocmask} showed the overlapping
 * {@code executeForCursorWindow → CursorWindow::maybeInflate → ashmem_create_region → tmpfile} calls).
 *
 * <p>Holding one lock across {@code SQLiteConnection.executeForCursorWindow}, the only way a query fills a window,
 * keeps the {@code tmpfile()} calls apart. It's the framework's own Java method, the same at every SDK (the native call
 * under it is Robolectric's bridge up to SDK 34 and the framework's own binding after). The lock is an interned string,
 * the one monitor every Robolectric sandbox of the JVM shares (each sandbox loads this class anew). {@link
 * ClearlistRobolectricConfig} puts this shadow on every Robolectric test; the rest of SQLiteConnection is Robolectric's
 * native shadow, unchanged.
 */
@Implements(
        className = "android.database.sqlite.SQLiteConnection",
        isInAndroidSdk = false,
        callNativeMethodsByDefault = true)
public class SerializedSQLiteConnection extends ShadowNativeSQLiteConnection {
    /** The JVM-wide monitor: interned strings are one object for every class loader. */
    private static final Object CURSOR_WINDOWS = "com.mwbm.clearlist.testing.screenshot.cursorWindows".intern();

    @RealObject private Object connection;

    @Implementation
    protected int executeForCursorWindow(
            String sql,
            Object[] bindArgs,
            CursorWindow window,
            int startPos,
            int requiredPos,
            boolean countAllRows,
            CancellationSignal cancellationSignal) {
        synchronized (CURSOR_WINDOWS) {
            return reflector(SQLiteConnectionReflector.class, connection)
                    .executeForCursorWindow(sql, bindArgs, window, startPos, requiredPos, countAllRows, cancellationSignal);
        }
    }

    /** The framework's own {@code executeForCursorWindow}. */
    @ForType(className = "android.database.sqlite.SQLiteConnection")
    interface SQLiteConnectionReflector {
        @Direct
        int executeForCursorWindow(
                String sql,
                Object[] bindArgs,
                CursorWindow window,
                int startPos,
                int requiredPos,
                boolean countAllRows,
                CancellationSignal cancellationSignal);
    }
}
