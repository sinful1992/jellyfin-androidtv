package org.jellyfin.androidtv.ui.composable

import androidx.fragment.app.Fragment
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.jellyfin.androidtv.ui.composable.compat.NavigationActionGate
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.NavigationAction

private class GateHome : Fragment()
private class GatePlayer : Fragment()

private val home = NavigationAction.NavigateFragment(Destination.Fragment(GateHome::class, mockk(relaxed = true)), true, false, false)
private val player = NavigationAction.NavigateFragment(Destination.Fragment(GatePlayer::class, mockk(relaxed = true)), true, false, false)

class NavigationActionGateTests : FunSpec({
	lateinit var applied: MutableList<NavigationAction>
	lateinit var gate: NavigationActionGate

	beforeTest {
		applied = mutableListOf()
		gate = NavigationActionGate { applied += it }
	}

	test("started: an action is applied at once") {
		gate.started = true
		gate.offer(home)
		applied shouldBe listOf(home)
		gate.hasPending.shouldBeFalse()
	}

	test("stopped: an action waits, then is applied on start") {
		gate.offer(home)
		applied.shouldBeEmpty()
		gate.hasPending.shouldBeTrue()

		gate.started = true
		applied shouldBe listOf(home)
		gate.hasPending.shouldBeFalse()
	}

	test("stopped: Back then a new screen keeps both, in order (upstream collectLatest drops the Back)") {
		gate.started = true
		gate.offer(player)
		gate.started = false

		gate.offer(NavigationAction.GoBack)
		gate.offer(player)
		applied shouldBe listOf(player)

		gate.started = true
		applied shouldBe listOf(player, NavigationAction.GoBack, player)
	}

	test("Nothing is never queued") {
		gate.offer(NavigationAction.Nothing)
		gate.hasPending.shouldBeFalse()
		gate.started = true
		applied.shouldBeEmpty()
	}

	test("start, stop, start again: nothing applied twice") {
		gate.offer(home)
		gate.started = true
		gate.started = false
		gate.started = true
		applied shouldBe listOf(home)
	}

	test("a stop raised while applying holds the rest") {
		val g = NavigationActionGate { action ->
			applied += action
			if (action == NavigationAction.GoBack) gateStop()
		}
		gateRef = g
		g.offer(NavigationAction.GoBack)
		g.offer(home)
		g.started = true
		applied shouldBe listOf(NavigationAction.GoBack)
		g.hasPending.shouldBeTrue()

		g.started = true
		applied shouldBe listOf(NavigationAction.GoBack, home)
	}

	test("many actions while stopped all arrive in order") {
		val many = List(50) { if (it % 2 == 0) NavigationAction.GoBack else home }
		many.forEach(gate::offer)
		gate.started = true
		applied shouldBe many
	}
})

private var gateRef: NavigationActionGate? = null
private fun gateStop() { gateRef?.started = false }
