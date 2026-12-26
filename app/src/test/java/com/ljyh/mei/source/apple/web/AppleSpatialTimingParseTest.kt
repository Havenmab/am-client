package com.ljyh.mei.source.apple.web

import com.google.gson.JsonNull
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleSpatialTimingParseTest {
    private fun parse(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun decodesBlindingLightsSpatialOffsets() {
        val attributes = parse(
            """
            {
              "supportsSmartTransitions": true,
              "spatialOffsets": {
                "alignmentDurationLimitInMilliseconds": 1200000,
                "endOffsetInMilliseconds": 1115,
                "isCloseMatch": true,
                "isLongAudio": false,
                "offsets": [
                  { "offsetInMilliseconds": 1115, "timeStampInMilliseconds": 0 },
                  { "offsetInMilliseconds": 1115, "timeStampInMilliseconds": 201618 }
                ],
                "spatialLeadingSilenceInMilliseconds": 1257,
                "spatialTrailingSilenceInMilliseconds": 1577,
                "startOffsetInMilliseconds": 1115,
                "stereoLeadingSilenceInMilliseconds": 171,
                "stereoTrailingSilenceInMilliseconds": 4197,
                "timeDrift": 15,
                "version": 4
              }
            }
            """.trimIndent()
        )
        val info = parseSongSpatialAttributes(attributes)
        assertEquals(true, info.supportsSmartTransitions)
        val offsets = info.spatialOffsets!!
        assertEquals(1200000L, offsets.alignmentDurationLimitMs)
        assertEquals(1115L, offsets.endOffsetMs)
        assertEquals(true, offsets.isCloseMatch)
        assertEquals(false, offsets.isLongAudio)
        assertEquals(1115L, offsets.startOffsetMs)
        assertEquals(1257L, offsets.spatialLeadingSilenceMs)
        assertEquals(1577L, offsets.spatialTrailingSilenceMs)
        assertEquals(171L, offsets.stereoLeadingSilenceMs)
        assertEquals(4197L, offsets.stereoTrailingSilenceMs)
        assertEquals(15.0, offsets.timeDriftMs!!, 0.0)
        assertEquals(4, offsets.version)
        assertEquals(
            listOf(
                AppleSpatialOffsetPoint(timeStampMs = 0L, offsetInMs = 1115L),
                AppleSpatialOffsetPoint(timeStampMs = 201618L, offsetInMs = 1115L),
            ),
            offsets.offsets,
        )
    }

    @Test
    fun stereoOnlyNullSpatialOffsetsStillYieldsInfo() {
        val info = parseSongSpatialAttributes(
            parse("""{"supportsSmartTransitions":true,"spatialOffsets":null}""")
        )
        assertEquals(true, info.supportsSmartTransitions)
        assertNull(info.spatialOffsets)
        assertNull(parseSpatialOffsets(JsonNull.INSTANCE))
        assertNull(parseSpatialOffsets(null))
    }

    @Test
    fun missingOrNonObjectSpatialOffsetsReturnNull() {
        val missing = parseSongSpatialAttributes(parse("""{"supportsSmartTransitions":false}"""))
        assertFalse(missing.supportsSmartTransitions!!)
        assertNull(missing.spatialOffsets)
        assertNull(parseSpatialOffsets(JsonParser.parseString("[]")))
        assertNull(parseSpatialOffsets(JsonParser.parseString("\u0022offset\u0022")))
        assertNull(parseSpatialOffsets(JsonParser.parseString("42")))
        assertNull(parseSpatialOffsets(JsonParser.parseString("{}")))
    }

    @Test
    fun emptyOrAllDirtyFieldsAreNotAnEmptyShell() {
        assertNull(
            parseSpatialOffsets(
                parse(
                    """
                    {
                      "startOffsetInMilliseconds": "1115",
                      "isCloseMatch": "true",
                      "timeDrift": "15",
                      "version": true,
                      "offsets": [
                        null,
                        7,
                        "bad",
                        {},
                        {"timeStampInMilliseconds": "0", "offsetInMilliseconds": 100},
                        {"timeStampInMilliseconds": 0},
                        {"offsetInMilliseconds": 100}
                      ]
                    }
                    """.trimIndent()
                )
            )
        )
    }

    @Test
    fun offsetsAreFilteredSortedAndDeduplicatedKeepingFirst() {
        val parsed = parseSpatialOffsets(
            parse(
                """
                {
                  "timeDrift": 15.5,
                  "offsets": [
                    {"timeStampInMilliseconds": 201618, "offsetInMilliseconds": 2222},
                    {"timeStampInMilliseconds": 0, "offsetInMilliseconds": 1115},
                    {"timeStampInMilliseconds": 201618, "offsetInMilliseconds": 9999},
                    {"timeStampInMilliseconds": 500, "offsetInMilliseconds": "bad"},
                    {"timeStampInMilliseconds": 500},
                    false
                  ]
                }
                """.trimIndent()
            )
        )!!
        assertEquals(15.5, parsed.timeDriftMs!!, 0.0)
        assertEquals(
            listOf(
                AppleSpatialOffsetPoint(0L, 1115L),
                AppleSpatialOffsetPoint(201618L, 2222L),
            ),
            parsed.offsets,
        )
    }

    @Test
    fun supportsSmartTransitionsMustBeBooleanAndMayBeMissing() {
        assertNull(
            parseSongSpatialAttributes(parse("""{"supportsSmartTransitions":"true"}"""))
                .supportsSmartTransitions
        )
        val empty = parseSongSpatialAttributes(parse("{}"))
        assertNull(empty.supportsSmartTransitions)
        assertNull(empty.spatialOffsets)
        assertTrue(parseSongSpatialAttributes(parse("""{"supportsSmartTransitions":true}""")).supportsSmartTransitions!!)
    }
}
