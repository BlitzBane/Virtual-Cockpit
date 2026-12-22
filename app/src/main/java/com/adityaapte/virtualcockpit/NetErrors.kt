package com.adityaapte.virtualcockpit

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** The error in words for the user: Android's own network texts ("Unable to resolve host ...") name servers. */
fun Throwable.plainMessage(): String {
    val chain = generateSequence(this) { it.cause }.take(5).toList()
    val offline = chain.any { it is UnknownHostException || it.message.orEmpty().contains("Unable to resolve host") }
    return when {
        offline -> "No internet connection"
        chain.any { it is ConnectException || it is NoRouteToHostException } -> "The server could not be reached"
        chain.any { it is SocketTimeoutException } -> "The server took too long to answer"
        else -> message?.takeIf { it.isNotBlank() } ?: "Failed"
    }
}
