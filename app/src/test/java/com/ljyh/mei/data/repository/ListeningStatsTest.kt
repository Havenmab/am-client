package com.ljyh.mei.data.repository

import com.google.gson.JsonParser
import com.ljyh.mei.data.model.melox.ListeningStatsSection
import com.ljyh.mei.data.model.melox.ListeningStatsSectionType
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.shared.SourceOnlineParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ListeningStatsTest {
    @Test
    fun durationChangesRoundToTheNearestMinuteWithoutRoundingOtherSectionTypes() {
        val seconds = listOf(29L, 30L, 59L, 60L, 8630L, Long.MAX_VALUE)
        val minutes = listOf(0L, 1L, 1L, 1L, 144L, Long.MAX_VALUE / 60)
        listOf(ListeningStatsSectionType.DurationIncrease, ListeningStatsSectionType.DurationDecrease).forEach { type ->
            assertEquals(minutes, seconds.map { ListeningStatsSection(type, it).durationChangeMinutes })
        }
        assertEquals(null, ListeningStatsSection(ListeningStatsSectionType.EarlySleep, 1790635203000L).durationChangeMinutes)
        assertEquals(null, ListeningStatsSection(ListeningStatsSectionType.LikedSongsPercent, 80L).durationChangeMinutes)
    }

    @Test
    fun archivedRankingKeepsSourceTrackIdsAndLegacyRankingsHaveNoDates() {
        val parser = SourceOnlineParser("qqmusic", ProviderInstanceId("installed:fixture"))
        val rows = JsonParser.parseString("""[{"song":{"id":"track-mid","name":"Song","artists":["Singer"]},"playCount":3}]""")
        val oldPage = parser.undatedPlayRecordPage(rows)
        assertNull(oldPage.date)
        assertEquals(emptyList<String>(), oldPage.availableDates)
        val dated = JsonParser.parseString("""{"date":"202611","availableDates":["202612","202611"],"records":$rows}""")
        val month = parser.playRecordPage(dated, "month", "202611")
        assertEquals(oldPage.records, month.records)
        assertEquals("qqmusic", month.records.single().song.track.ref.providerId)
        assertEquals("track-mid", month.records.single().song.id)
        assertEquals(3, month.records.single().playCount)
        assertEquals("202611", month.date)
        assertEquals(listOf("202612", "202611"), month.availableDates)
        val emptyWeek = JsonParser.parseString("""{"date":"20240229","availableDates":["20240229","20240222"],"records":[]}""")
        assertEquals("20240229", parser.playRecordPage(emptyWeek, "week", null).date)
    }

    @Test
    fun rankingsRejectAnUnrequestedPeriodOrInvalidDateDirectory() {
        val parser = SourceOnlineParser("qqmusic", ProviderInstanceId("installed:fixture"))
        fun rejected(period: String, requested: String?, selected: String, directory: String) {
            val page = JsonParser.parseString("""{"date":"$selected","availableDates":$directory,"records":[]}""")
            val error = assertThrows(SourceException::class.java) { parser.playRecordPage(page, period, requested) }
            assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
        }
        rejected("month", "202611", "202612", """["202612","202611"]""")
        rejected("month", null, "202611", """["202612","202611"]""")
        rejected("month", "202610", "202610", """["202612","202611"]""")
        rejected("month", null, "202612", """["202612","202612"]""")
        rejected("month", null, "202611", """["202611","202612"]""")
        rejected("month", null, "202613", """["202613"]""")
        rejected("week", null, "20230229", """["20230229"]""")
        rejected("week", null, "202611", """["202611"]""")
    }
}
