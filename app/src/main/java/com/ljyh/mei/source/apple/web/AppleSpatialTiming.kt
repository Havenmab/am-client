package com.ljyh.mei.source.apple.web

import com.google.gson.JsonElement
import com.google.gson.JsonObject

data class AppleSpatialOffsetPoint(
    val timeStampMs: Long,
    val offsetInMs: Long,
)

data class AppleSpatialOffsets(
    val alignmentDurationLimitMs: Long? = null,
    val endOffsetMs: Long? = null,
    val isCloseMatch: Boolean? = null,
    val isLongAudio: Boolean? = null,
    val startOffsetMs: Long? = null,
    val spatialLeadingSilenceMs: Long? = null,
    val spatialTrailingSilenceMs: Long? = null,
    val stereoLeadingSilenceMs: Long? = null,
    val stereoTrailingSilenceMs: Long? = null,
    val timeDriftMs: Double? = null,
    val version: Int? = null,
    val offsets: List<AppleSpatialOffsetPoint> = emptyList(),
)

data class AppleSongSpatialInfo(
    val supportsSmartTransitions: Boolean? = null,
    val spatialOffsets: AppleSpatialOffsets? = null,
)

/** Decodes the spatialOffsets object; null or an empty shell yields null. */
internal fun parseSpatialOffsets(element: JsonElement?): AppleSpatialOffsets? {
    val obj = element.objectOrNull() ?: return null
    val offsets = obj.get("offsets").arrayOrNull()?.mapNotNull { entry ->
        val row = entry.objectOrNull() ?: return@mapNotNull null
        val timeStamp = row.wholeNumber("timeStampInMilliseconds") ?: return@mapNotNull null
        val offset = row.wholeNumber("offsetInMilliseconds") ?: return@mapNotNull null
        AppleSpatialOffsetPoint(timeStamp, offset)
    }?.sortedBy(AppleSpatialOffsetPoint::timeStampMs)
        ?.distinctBy(AppleSpatialOffsetPoint::timeStampMs)
        .orEmpty()
    val result = AppleSpatialOffsets(
        alignmentDurationLimitMs = obj.wholeNumber("alignmentDurationLimitInMilliseconds"),
        endOffsetMs = obj.wholeNumber("endOffsetInMilliseconds"),
        isCloseMatch = obj.flag("isCloseMatch"),
        isLongAudio = obj.flag("isLongAudio"),
        startOffsetMs = obj.wholeNumber("startOffsetInMilliseconds"),
        spatialLeadingSilenceMs = obj.wholeNumber("spatialLeadingSilenceInMilliseconds"),
        spatialTrailingSilenceMs = obj.wholeNumber("spatialTrailingSilenceInMilliseconds"),
        stereoLeadingSilenceMs = obj.wholeNumber("stereoLeadingSilenceInMilliseconds"),
        stereoTrailingSilenceMs = obj.wholeNumber("stereoTrailingSilenceInMilliseconds"),
        timeDriftMs = obj.doubleNumber("timeDrift"),
        version = obj.integerNumber("version"),
        offsets = offsets,
    )
    return result.takeUnless {
        it.alignmentDurationLimitMs == null &&
            it.endOffsetMs == null &&
            it.isCloseMatch == null &&
            it.isLongAudio == null &&
            it.startOffsetMs == null &&
            it.spatialLeadingSilenceMs == null &&
            it.spatialTrailingSilenceMs == null &&
            it.stereoLeadingSilenceMs == null &&
            it.stereoTrailingSilenceMs == null &&
            it.timeDriftMs == null &&
            it.version == null &&
            it.offsets.isEmpty()
    }
}

internal fun parseSongSpatialAttributes(attributes: JsonObject): AppleSongSpatialInfo =
    AppleSongSpatialInfo(
        supportsSmartTransitions = attributes.flag("supportsSmartTransitions"),
        spatialOffsets = parseSpatialOffsets(attributes.child("spatialOffsets")),
    )
