package com.shreyas.pdfreader

import com.shreyas.pdfreader.audio.SpeechProblem
import com.shreyas.pdfreader.audio.message
import com.shreyas.pdfreader.audio.problemOf
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SpeechTest {

    @Test
    fun eachRefusalOfTheWebsiteHasItsReason() {
        assertEquals(SpeechProblem.Limit(5), problemOf(429, """{"error":"limit","used":950000,"limit":950000,"resets":5}"""))
        assertEquals(SpeechProblem.WrongPassword, problemOf(401, """{"error":"password"}"""))
        assertEquals(SpeechProblem.Unavailable, problemOf(502, """{"error":"google"}"""))
        // Only the website itself may say that the limit is reached.
        assertEquals(SpeechProblem.Unavailable, problemOf(429, "<html>Too many requests</html>"))
        assertEquals(SpeechProblem.Unavailable, problemOf(404, ""))
    }

    @Test
    fun theLimitSaysWhenItEndsInTheTimeOfThePhone() {
        val limit = SpeechProblem.Limit(Instant.parse("2027-02-01T08:00:00Z").toEpochMilli())
        assertEquals(
            "Monthly limit reached. New audio resumes on 1 February, 1:30 pm. Pages already prepared still play.",
            message(limit, ZoneId.of("Asia/Kolkata")),
        )
    }
}
