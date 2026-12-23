package com.ljyh.mei.source.apple.web

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppleMusicFlexParseTest {
    @Test
    fun decodesVideoEventsLikeTheTarget() {
        val json = """
            {"data":[{"id":"1","type":"flexml-analysis","attributes":{
              "videoEvents":{
                "timeInSeconds":[0,0.48,0.99,1.49,1.99,2.5,3,3.5,4,4.5,5],
                "score":[200,875,200,200,200,699,200,200,200,400,999]
              }
            }}]}
        """.trimIndent()
        val events = parseFlexEvents(JsonParser.parseString(json).asJsonObject)
        // 999 is filtered; 875 -> scale3 amplitude .75, 699 -> scale2 amplitude .99,
        // 400 -> scale1, others are scale0 beats.
        assertEquals(10, events.size)
        assertEquals(AppleFlexEvent(0.0, 0, 0.0), events[0])
        assertEquals(AppleFlexEvent(0.48, 3, 0.75), events[1])
        assertEquals(AppleFlexEvent(2.5, 2, 0.99), events[5])
        assertEquals(AppleFlexEvent(4.5, 1, 0.0), events[9])
    }

    @Test
    fun malformedArraysDegradeToEmpty() {
        val json = """
            {"data":[{"id":"1","type":"flexml-analysis","attributes":{"videoEvents":{
              "timeInSeconds":[0,1],"score":[400]
            }}}]}
        """.trimIndent()
        assertEquals(1, parseFlexEvents(JsonParser.parseString(json).asJsonObject).size)
        assertEquals(emptyList<AppleFlexEvent>(), parseFlexEvents(JsonParser.parseString("{}").asJsonObject))
    }
}
