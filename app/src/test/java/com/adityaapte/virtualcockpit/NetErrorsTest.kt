package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NetErrorsTest {
    @Test fun networkErrorsReadAsPlainWords() {
        assertEquals("No internet connection", UnknownHostException("Unable to resolve host \"example.org\"").plainMessage())
        assertEquals("No internet connection", RuntimeException("wrapped", UnknownHostException("x")).plainMessage())
        assertEquals("The server took too long to answer", SocketTimeoutException("timeout").plainMessage())
    }

    @Test fun theAppsOwnMessagesAreKept() {
        assertEquals("OpenStreetMap has no taxiway data here", IllegalStateException("OpenStreetMap has no taxiway data here").plainMessage())
        assertEquals("Failed", RuntimeException().plainMessage())
    }
}
