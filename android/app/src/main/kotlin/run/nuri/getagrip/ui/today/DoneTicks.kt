// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.today

import androidx.compose.runtime.mutableStateMapOf
import java.util.UUID

/// Which routines were finished behind something that covered Today (the runner, the log
/// sheet), so their tick pops when the card is back in view and not underneath the cover.
///
/// Only what that cover added: a launch, a change of person and a new day pop nothing.
internal class DoneTicks {
    private var before: Set<UUID>? = null
    private val ticks = mutableStateMapOf<UUID, Int>()

    fun of(routine: UUID): Int = ticks[routine] ?: 0

    fun covered(done: Set<UUID>) { before = done }

    fun uncovered(done: Set<UUID>) {
        val already = before ?: return
        before = null
        (done - already).forEach { ticks[it] = of(it) + 1 }
    }
}
