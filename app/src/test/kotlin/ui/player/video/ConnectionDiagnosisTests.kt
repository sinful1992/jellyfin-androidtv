package org.jellyfin.androidtv.ui.player.video

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.RouteInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Task 297: the no-connection warning names what is missing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectionDiagnosisTests {
	private val loopback = InetAddress.getLoopbackAddress()

	private fun network(vararg gateways: String?) = mockk<ConnectivityManager> {
		every { activeNetwork } returns mockk<Network>()
		every { getLinkProperties(any()) } returns mockk<LinkProperties> {
			every { routes } returns gateways.map { address ->
				mockk<RouteInfo> {
					every { isDefaultRoute } returns true
					every { gateway } returns address?.let { InetAddress.getByName(it) }
				}
			}
		}
	}

	private fun check(
		manager: ConnectivityManager? = network("192.168.1.1"),
		url: String? = "http://server",
		server: Boolean = false,
		router: Boolean = false,
	) = runBlocking { ConnectionDiagnosis(manager, { url }, { server }, { router }).check() }

	@Test
	fun `each missing step is named, the nearest first`() {
		assertEquals(MissingConnection.ROUTER, check())
		assertEquals(MissingConnection.SERVER, check(router = true))
		assertEquals(MissingConnection.NETWORK, check(manager = mockk { every { activeNetwork } returns null }))
	}

	@Test
	fun `a server that answers clears a router that does not`() = assertNull(check(server = true))

	@Test
	fun `a router counts when one of its addresses answers`() {
		// An fe80 address cannot be reached without the interface it is on
		for (gateways in listOf(arrayOf("fe80::1", "192.168.1.1"), arrayOf("192.168.1.1", "fe80::1"))) {
			val answers = { router: InetAddress -> router.hostAddress == "192.168.1.1" }
			val diagnosis = ConnectionDiagnosis(network(*gateways), { "http://server" }, { false }, answers)
			assertEquals(MissingConnection.SERVER, runBlocking { diagnosis.check() })
		}
		assertEquals(MissingConnection.ROUTER, check(manager = network("fe80::1", "192.168.1.1")))
	}

	@Test
	fun `a question that goes wrong gives no reason and no crash`() {
		val wrong: () -> Boolean = { throw IllegalArgumentException("odd address") }
		for (diagnosis in listOf(
			ConnectionDiagnosis(network("192.168.1.1"), { "http://server" }, { wrong() }, { true }),
			ConnectionDiagnosis(network("192.168.1.1"), { "http://server" }, { false }, { wrong() }),
			ConnectionDiagnosis(mockk { every { activeNetwork } throws SecurityException() }, { "http://server" }, { false }, { true }),
		)) assertNull(runBlocking { diagnosis.check() })
	}

	@Test
	fun `what cannot be told is not blamed on anything`() {
		assertNull("no connectivity service", check(manager = null))
		assertNull("signed out", check(url = null))
		assertNull("no routes", check(manager = network()))
		assertNull("a VPN has no gateway", check(manager = network(null, "0.0.0.0")))
		val changing = mockk<ConnectivityManager> {
			every { activeNetwork } returns mockk<Network>()
			every { getLinkProperties(any()) } returns null
		}
		assertNull("the network went away meanwhile", check(manager = changing))
	}

	@Test
	fun `a refused connection is a sign of life`() {
		val port = ServerSocket(0, 1, loopback).use { it.localPort }
		assertTrue(answersTcp(loopback, port))
		assertFalse("and no answer from a server", answersHttp("http://127.0.0.1:$port"))
	}

	@Test
	fun `any answer of the server counts, silence does not`() {
		for (status in listOf("200 OK", "503 Service Unavailable", "404 Not Found")) ServerSocket(0, 5, loopback).use { socket ->
			thread(isDaemon = true) {
				runCatching {
					socket.accept().use {
						val reader = it.getInputStream().bufferedReader()
						while (reader.readLine().orEmpty().isNotEmpty()) Unit
						it.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
					}
				}
			}
			assertTrue(status, answersHttp("http://127.0.0.1:${socket.localPort}/"))
		}
		// Takes the connection and says nothing, as a server that hangs
		ServerSocket(0, 5, loopback).use { assertFalse(answersHttp("http://127.0.0.1:${it.localPort}")) }
	}

	@Test
	fun `an address that is no address does not crash`() {
		assertFalse(answersHttp("http://no-such-host.invalid"))
		assertFalse(answersHttp("not an address"))
	}

	@Test
	fun `both are asked at once, and leaving interrupts the wait`() = runBlocking {
		val slow: () -> Boolean = { Thread.sleep(1_000); false }
		val diagnosis = ConnectionDiagnosis(network("192.168.1.1"), { "http://server" }, { slow() }, { slow() })
		withTimeout(1_800.milliseconds) { assertEquals(MissingConnection.ROUTER, diagnosis.check()) }

		val never: () -> Boolean = { Thread.sleep(60_000); false }
		val stuck = ConnectionDiagnosis(network("192.168.1.1"), { "http://server" }, { never() }, { never() })
		withTimeout(5.seconds) { assertNull(withTimeoutOrNull(200.milliseconds) { stuck.check() }) }
		delay(1)
	}
}
