// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip

import android.database.CursorWindow
import android.os.CancellationSignal
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowNativeSQLiteConnection
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector

/** Keeps the test JVM from freezing on a Mac. `robolectric.properties` puts it in every test.
 *
 * A result over 16 KB makes Robolectric call `tmpfile()`, which blocks all signals and then
 * puts back what it found. On macOS both happen to every thread. When two reads overlap, the
 * second finds everything blocked and puts that back for good; the next null pointer the JVM
 * catches by signal is then retried for ever, wherever the app happened to be. */
@Implements(className = "android.database.sqlite.SQLiteConnection", isInAndroidSdk = false, callNativeMethodsByDefault = true)
class OneLongReadAtATime : ShadowNativeSQLiteConnection() {
    @RealObject private lateinit var connection: Any

    /// Here the read already has its connection, so nobody waits for one while holding this.
    /// A literal is one object in the whole JVM; a class is one per Android version tested.
    @Implementation
    fun executeForCursorWindow(
        sql: String?, bindArgs: Array<Any?>?, window: CursorWindow?, startPos: Int, requiredPos: Int,
        countAllRows: Boolean, cancellationSignal: CancellationSignal?,
    ): Int = synchronized("one long read at a time") {
        reflector(Real::class.java, connection)
            .executeForCursorWindow(sql, bindArgs, window, startPos, requiredPos, countAllRows, cancellationSignal)
    }

    @ForType(className = "android.database.sqlite.SQLiteConnection")
    interface Real {
        @Direct fun executeForCursorWindow(
            sql: String?, bindArgs: Array<Any?>?, window: CursorWindow?, startPos: Int, requiredPos: Int,
            countAllRows: Boolean, cancellationSignal: CancellationSignal?,
        ): Int
    }
}
