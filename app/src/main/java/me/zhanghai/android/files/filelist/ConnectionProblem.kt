package me.zhanghai.android.files.filelist

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

// Sorts out why a folder couldn't be listed, so that it can be said in plain words.
enum class ConnectionProblem {
    HOST_NOT_FOUND,
    UNREACHABLE,
    REFUSED,
    TIMEOUT,
    SECURITY,
    ACCESS_DENIED,
    NOT_FOUND,
    DISCONNECTED,
    OTHER
}

fun findConnectionProblem(throwable: Throwable): ConnectionProblem {
    val causes = generateSequence(throwable) { it.cause }.take(10).toList()
    // Libraries don't share exception types, so the names and messages are looked at as well.
    val text = causes.joinToString("\n") { "${it.javaClass.simpleName}: ${it.message}" }
        .lowercase()
    fun has(vararg words: String): Boolean = words.any { it in text }
    return when {
        causes.any { it is UnknownHostException } -> ConnectionProblem.HOST_NOT_FOUND
        causes.any { it is NoRouteToHostException } ||
            has("enetunreach", "ehostunreach", "network is unreachable") ->
            ConnectionProblem.UNREACHABLE
        causes.any { it is SocketTimeoutException } ||
            has("etimedout", "timed out", "timeoutexception") -> ConnectionProblem.TIMEOUT
        causes.any { it is ConnectException } || has("econnrefused", "connection refused") ->
            ConnectionProblem.REFUSED
        causes.any { it is SSLException } -> ConnectionProblem.SECURITY
        has("accessdeniedexception", "userauthexception", "status_logon_failure",
            "status_access_denied", "no password found", "no authentication found") ->
            ConnectionProblem.ACCESS_DENIED
        has("nosuchfileexception") -> ConnectionProblem.NOT_FOUND
        causes.any { it is SocketException } ||
            has("connectionclosedexception", "connection reset", "broken pipe") ->
            ConnectionProblem.DISCONNECTED
        else -> ConnectionProblem.OTHER
    }
}

val ConnectionProblem.isNetworkProblem: Boolean
    get() = when (this) {
        ConnectionProblem.HOST_NOT_FOUND, ConnectionProblem.UNREACHABLE,
        ConnectionProblem.REFUSED, ConnectionProblem.TIMEOUT,
        ConnectionProblem.DISCONNECTED -> true
        else -> false
    }

// Whether a host can only be reached from inside its own network.
fun isLocalHost(host: String): Boolean {
    val parts = host.split('.')
    val numbers = parts.map { it.toIntOrNull() }
    if (parts.size == 4 && numbers.all { it != null && it in 0..255 }) {
        val first = numbers[0]!!
        val second = numbers[1]!!
        return first == 10 || (first == 192 && second == 168) ||
            (first == 172 && second in 16..31)
    }
    return host.endsWith(".local", true) || (parts.size == 1 && ':' !in host)
}
