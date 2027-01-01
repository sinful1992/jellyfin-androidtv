package org.jellyfin.androidtv.ui.player.video

import android.net.ConnectivityManager
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import org.jellyfin.androidtv.R
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLException

/** The first thing missing on the way to the server. */
enum class MissingConnection(@StringRes val explanation: Int) {
	NETWORK(R.string.connection_missing_network),
	ROUTER(R.string.connection_missing_router),
	SERVER(R.string.connection_missing_server),
}

/** Finds out what is missing while there is no connection. Only looks, and repairs nothing. */
class ConnectionDiagnosis(
	private val connectivityManager: ConnectivityManager?,
	private val serverUrl: () -> String?,
	private val serverAnswers: (url: String) -> Boolean = ::answersHttp,
	private val routerAnswers: (router: InetAddress) -> Boolean = ::isAlive,
) {
	/** What is missing, or null when nothing is or it cannot be told. Takes a few seconds at most. */
	suspend fun check(): MissingConnection? = coroutineScope {
		val connectivityManager = connectivityManager ?: return@coroutineScope null
		val network = connectivityManager.activeNetwork ?: return@coroutineScope MissingConnection.NETWORK
		val url = serverUrl() ?: return@coroutineScope null
		// None on a VPN, where the router cannot be asked
		val router = connectivityManager.getLinkProperties(network)?.routes.orEmpty()
			.firstOrNull { it.isDefaultRoute && it.gateway?.isAnyLocalAddress == false }
			?.gateway

		val server = async { runInterruptible(Dispatchers.IO) { serverAnswers(url) } }
		val isRouterAlive = async { router?.let { runInterruptible(Dispatchers.IO) { routerAnswers(it) } } }

		// The server first: when it answers, a router that ignores these questions is not to blame.
		when {
			server.await() -> null
			isRouterAlive.await() == true -> MissingConnection.SERVER
			isRouterAlive.await() == false -> MissingConnection.ROUTER
			else -> null
		}
	}
}

private const val SERVER_TIMEOUT = 3_000
private const val PING_TIMEOUT = 2_000
private const val PORT_TIMEOUT = 700
private val routerPorts = listOf(80, 443, 53)

/** Any answer counts, also an error or a certificate that is not trusted. */
internal fun answersHttp(url: String): Boolean = try {
	val connection = URL("${url.trimEnd('/')}/System/Ping").openConnection() as HttpURLConnection
	connection.connectTimeout = SERVER_TIMEOUT
	connection.readTimeout = SERVER_TIMEOUT
	connection.useCaches = false
	try {
		connection.responseCode > 0
	} finally {
		connection.disconnect()
	}
} catch (_: SSLException) {
	true
} catch (_: IOException) {
	false
}

/** Not every router answers a ping, but one that refuses a connection is there too. */
internal fun isAlive(address: InetAddress): Boolean =
	runCatching { address.isReachable(PING_TIMEOUT) }.getOrDefault(false) || routerPorts.any { answersTcp(address, it) }

internal fun answersTcp(address: InetAddress, port: Int): Boolean = try {
	Socket().use { it.connect(InetSocketAddress(address, port), PORT_TIMEOUT) }
	true
} catch (error: IOException) {
	// Android reports every failure of a connect with the same exception, "no route to host" too.
	error.message?.contains("refused", ignoreCase = true) == true
}
