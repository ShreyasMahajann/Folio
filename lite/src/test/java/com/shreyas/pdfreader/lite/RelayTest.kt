package com.shreyas.pdfreader.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelayTest {
    private fun parse(text: String) = Relay.parseRequest(text.reader().buffered())

    @Test
    fun parseRequest_takesOnlyWhatThePageSends() {
        assertEquals("GET" to "/api/state?since=", parse("GET /api/state?since= HTTP/1.1\r\nHost: x\r\n\r\n"))
        assertEquals("POST" to "/open/notes", parse("POST /open/notes HTTP/1.1\r\n\r\n"))
        assertNull(parse("GET http://other/ HTTP/1.1\r\n\r\n"))
        assertNull(parse("PUT / HTTP/1.1\r\n\r\n"))
        assertNull(parse(""))
    }
}
