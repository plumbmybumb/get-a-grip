// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import run.nuri.getagrip.store.ProfileID
import java.util.UUID
import kotlin.test.assertEquals

/// Switching person and back must land where each of them was: the same shapes the root
/// uses (a tab, a state holder per tab, a list, a pager), under the real host.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h820dp-mdpi")
class ProfileStateTests {
    @get:Rule val compose = createComposeRule()

    private val friend = ProfileID(UUID.fromString("11111111-2222-3333-4444-555555555555"))
    private var person by mutableStateOf(ProfileID.own)

    private lateinit var tab: MutableState<String>
    private lateinit var open: MutableState<Set<String>>
    private lateinit var passing: MutableState<Int>
    private lateinit var list: LazyListState
    private lateinit var deck: PagerState

    @androidx.compose.runtime.Composable
    private fun Screen() {
        tab = rememberSaveable { mutableStateOf("today") }
        passing = remember { mutableStateOf(0) }
        val tabs = rememberSaveableStateHolder()
        tabs.SaveableStateProvider(tab.value) {
            open = rememberSaveable { mutableStateOf(emptySet()) }
            list = rememberLazyListState()
            deck = rememberPagerState { 4 }
            Column {
                LazyColumn(Modifier.height(200.dp), state = list) {
                    items(100) { Text("row $it", Modifier.height(48.dp)) }
                }
                HorizontalPager(deck, Modifier.size(200.dp)) { Text("page $it") }
            }
        }
    }

    private fun move(tabName: String, card: String, row: Int, page: Int) {
        compose.runOnIdle { tab.value = tabName }
        compose.waitForIdle()
        compose.runOnIdle {
            open.value = setOf(card)
            passing.value = row
            runBlocking { list.scrollToItem(row); deck.scrollToPage(page) }
        }
        compose.waitForIdle()
    }

    private fun assertAt(tabName: String, cards: Set<String>, row: Int, page: Int) = compose.runOnIdle {
        assertEquals(tabName, tab.value)
        assertEquals(cards, open.value)
        assertEquals(row, list.firstVisibleItemIndex)
        assertEquals(page, deck.currentPage)
    }

    private fun show(id: ProfileID) {
        compose.runOnIdle { person = id }
        compose.waitForIdle()
    }

    @Test fun goingToSomebodyElseAndBackKeepsBothPlaces() {
        compose.setContent { ProfileState(person) { Screen() } }
        move("maxes", "half crimp", row = 30, page = 2)

        show(friend)
        assertAt("today", emptySet(), row = 0, page = 0)
        compose.runOnIdle { assertEquals(0, passing.value, "nothing merely remembered crosses over") }
        move("history", "pinch", row = 12, page = 3)

        show(ProfileID.own)
        assertAt("maxes", setOf("half crimp"), row = 30, page = 2)

        show(friend)
        assertAt("history", setOf("pinch"), row = 12, page = 3)
    }

    /// The system reclaims the app while a friend is on screen: both places come back.
    @Test fun bothPlacesSurviveTheAppBeingReclaimed() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { ProfileState(person) { Screen() } }
        move("maxes", "half crimp", row = 30, page = 2)
        show(friend)
        move("history", "pinch", row = 12, page = 3)

        restoration.emulateSavedInstanceStateRestore()
        assertAt("history", setOf("pinch"), row = 12, page = 3)
        show(ProfileID.own)
        assertAt("maxes", setOf("half crimp"), row = 30, page = 2)
    }
}
