package com.ljyh.mei.utils.lyric


import com.ljyh.mei.utils.lyric.xml.SimpleXmlParser
import com.ljyh.mei.utils.lyric.xml.XmlElement
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.karaoke.PhoneticLevel
import com.mocharealm.accompanist.lyrics.core.model.karaoke.copy
import com.mocharealm.accompanist.lyrics.core.model.karaoke.mapper.contentToString
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.core.parser.ILyricsParser
import com.mocharealm.accompanist.lyrics.core.utils.PhoneticProvider
import kotlin.collections.get

class TTMLParser(
    private val fallbackPhoneticProvider: PhoneticProvider? = null,
) : ILyricsParser {
    private data class ITunesTranslation(
        val main: String?,
        val accompaniment: List<String?>,
    )

    private data class ITunesTransliteration(
        val main: List<ITunesPhonetic>,
        val accompaniment: List<List<ITunesPhonetic>>,
    )

    private data class ITunesPhonetic(
        val text: String,
        val timing: IntRange?,
    )

    override fun canParse(content: String): Boolean =
        content.contains("http://www.w3.org/ns/ttml")

    override fun parse(lines: List<String>): SyncedLyrics {
        return parse(lines.joinToString("") { it.trimIndent() })
    }

    // Workaround for AMLL and other tools not strictly following the spec
    private fun preformattingTTML(content: String): String =
        content
            .replace(" </span><span", "</span> <span")
            .replace(",</span><span", ",</span> <span")

    private fun decodeXmlEntities(text: String): String {
        if (!text.contains('&')) return text
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
    }

    private fun splitTranslationByBracket(text: String): Pair<String, String?> {
        if (!text.endsWith('）')) return Pair(text.trim(), null)
        val bracketStart = text.lastIndexOf('（')
        if (bracketStart == -1) return Pair(text.trim(), null)

        val outside = text.substring(0, bracketStart).trim()
        val inside = text.substring(bracketStart + 1, text.length - 1).trim()
        return Pair(outside, inside.ifEmpty { null })
    }

    private fun XmlElement.attr(vararg names: String) =
        attributes.firstOrNull { it.name in names }?.value

    private fun XmlElement.hasRole(role: String) =
        attributes.any { it.name.endsWith(":role") && it.value == role }

    private val XmlElement.rubyType: String?
        get() = attributes.firstOrNull { it.name == "ruby" || it.name.endsWith(":ruby") }?.value

    override fun parse(content: String): SyncedLyrics {
        val root = SimpleXmlParser().parse(preformattingTTML(content))

        val agentAlignments = parseMetadata(root)
        val translations = parseITunesTranslations(root)
        val transliterations = parseITunesTransliterations(root)

        val parsedLines = findAllPElements(root).mapNotNull { pElement ->
            parseSingleLine(pElement, agentAlignments, translations, transliterations)
        }

        val syncedLyrics = SyncedLyrics(lines = parsedLines.sortedBy { it.start })
        return applyFallbackPhonetics(syncedLyrics)
    }

    private fun extractAllText(element: XmlElement): String = buildString {
        append(element.text)
        for (child in element.children) {
            if (child.hasRole("x-translation") || child.hasRole("x-bg") || child.hasRole("x-roman")) {
                continue
            }
            when (child.rubyType) {
                "text", "textContainer", "delimiter" -> Unit
                else -> append(extractAllText(child))
            }
        }
    }

    private fun parseSingleLine(
        p: XmlElement,
        alignments: Map<String, KaraokeAlignment>,
        translations: Map<String, ITunesTranslation>,
        transliterations: Map<String, ITunesTransliteration>,
    ): ISyncedLine? {
        val start = p.attr("begin")?.parseAsTime() ?: return null
        val end = p.attr("end")?.parseAsTime() ?: return null
        val agentId = p.attr("ttm:agent")
        val itunesKey = p.attr("itunes:key", "key")

        val itunesTransliteration = transliterations[itunesKey]
        val syllables = parseSyllablesFromChildren(p.children).withTransliteration(itunesTransliteration?.main)

        val linePhonetic =
            p.children.firstOrNull { it.name == "span" && it.hasRole("x-roman") }?.text?.trim()

        val inlineTranslation = p.children.firstOrNull {
            it.name == "span" && it.hasRole("x-translation") && !it.hasRole("x-bg")
        }?.text?.trim()
        val itunesTranslation = translations[itunesKey]
        val mainTranslation = inlineTranslation ?: itunesTranslation?.main

        val accompanimentLines = p.children
            .filter { it.name == "span" && it.hasRole("x-bg") }
            .mapIndexedNotNull { index, bgSpan ->
                val bgKey = bgSpan.attr("itunes:key", "key")?.takeUnless { it == itunesKey }
                val keyedTranslation = translations[bgKey]
                val keyedTransliteration = transliterations[bgKey]?.main
                parseAccompaniment(
                    bgSpan,
                    alignments[agentId],
                    keyedTranslation?.accompaniment?.firstOrNull()
                        ?: keyedTranslation?.main
                        ?: itunesTranslation?.accompaniment?.getOrNull(index),
                    keyedTransliteration?.takeIf { it.isNotEmpty() }
                        ?: itunesTransliteration?.accompaniment?.getOrNull(index),
                )
            }

        val mainSyllables = syllables.ifEmpty {
            val content = decodeXmlEntities(extractAllText(p)).trim()
            if (accompanimentLines.isEmpty()) {
                if (content.isEmpty()) return null
                return SyncedLine(content = content, translation = mainTranslation, start = start, end = end)
            }
            // A line-timed lead can still contain a word-timed backing voice.
            if (content.isEmpty()) emptyList() else listOf(KaraokeSyllable(content, start, end))
        }

        return KaraokeLine.MainKaraokeLine(
            syllables = mainSyllables,
            translation = mainTranslation,
            alignment = alignments[agentId] ?: KaraokeAlignment.Start,
            start = start,
            end = end,
            accompanimentLines = accompanimentLines.ifEmpty { null },
            phonetic = linePhonetic
        )
    }

    private fun parseAccompaniment(
        bgSpan: XmlElement,
        alignment: KaraokeAlignment?,
        keyedTranslation: String?,
        transliteration: List<ITunesPhonetic>?,
    ): KaraokeLine.AccompanimentKaraokeLine? {
        val syllables = parseSyllablesFromChildren(bgSpan.children).withTransliteration(transliteration)
        if (syllables.isEmpty()) return null

        val bgTranslation =
            bgSpan.children.firstOrNull { it.hasRole("x-translation") }?.text?.trim()
                ?: keyedTranslation

        return KaraokeLine.AccompanimentKaraokeLine(
            syllables = syllables,
            translation = bgTranslation,
            alignment = alignment ?: KaraokeAlignment.Start,
            start = bgSpan.attr("begin")?.parseAsTime() ?: syllables.first().start,
            end = bgSpan.attr("end")?.parseAsTime() ?: syllables.last().end
        )
    }

    private fun parseITunesTranslations(element: XmlElement): Map<String, ITunesTranslation> {
        val translations = mutableMapOf<String, ITunesTranslation>()
        fun findTranslations(elem: XmlElement) {
            if (elem.name == "translation" || elem.name.endsWith(":translation")) {
                for (textElement in elem.children) {
                    if (textElement.name != "text") continue
                    val key = textElement.attr("for") ?: continue
                    val main = textElement.text.trim()
                    val accompaniment = textElement.children
                        .filter { it.hasRole("x-bg") }
                        .map { extractAllText(it).trim().ifEmpty { null } }

                    if (accompaniment.isNotEmpty()) {
                        translations[key] = ITunesTranslation(
                            main = main.ifEmpty { translations[key]?.main },
                            accompaniment = accompaniment,
                        )
                    } else if (main.isNotEmpty()) {
                        val (mainText, bracketedText) = splitTranslationByBracket(main)
                        translations[key] = ITunesTranslation(mainText, listOfNotNull(bracketedText))
                    }
                }
            }
            elem.children.forEach { findTranslations(it) }
        }
        findTranslations(element)
        return translations
    }

    private fun parseITunesTransliterations(element: XmlElement): Map<String, ITunesTransliteration> {
        val transliterations = mutableMapOf<String, ITunesTransliteration>()
        fun findTransliterations(elem: XmlElement) {
            if (elem.name == "transliteration" || elem.name.endsWith(":transliteration")) {
                for (textElement in elem.children) {
                    if (textElement.name != "text") continue
                    val key = textElement.attr("for") ?: continue
                    val spans = textElement.children.filter { it.name == "span" }
                    val main = spans
                        .filterNot { it.hasRole("x-bg") }
                        .map(::parseITunesPhonetic)
                    val accompaniment = spans
                        .filter { it.hasRole("x-bg") }
                        .map { background ->
                            background.children.filter { it.name == "span" }
                                .map(::parseITunesPhonetic)
                        }
                    if (main.isNotEmpty() || accompaniment.isNotEmpty()) {
                        transliterations[key] = ITunesTransliteration(main, accompaniment)
                    }
                }
            }
            elem.children.forEach { findTransliterations(it) }
        }

        findTransliterations(element)
        return transliterations
    }

    private fun parseITunesPhonetic(span: XmlElement): ITunesPhonetic {
        val start = span.attr("begin")?.parseAsTime()
        val end = span.attr("end")?.parseAsTime()
        val timing = if (start != null && end != null && end >= start) start..end else null
        return ITunesPhonetic(decodeXmlEntities(span.text).trim(), timing)
    }

    private fun List<KaraokeSyllable>.withTransliteration(
        transliteration: List<ITunesPhonetic>?,
    ): List<KaraokeSyllable> {
        if (transliteration.isNullOrEmpty()) return this
        val timed = mutableMapOf<IntRange, ArrayDeque<String>>()
        for (phonetic in transliteration) {
            val range = phonetic.timing ?: continue
            timed.getOrPut(range) { ArrayDeque(1) }.addLast(phonetic.text)
        }
        val useUntimedPositions = transliteration.size == size
        if (timed.isEmpty() && !useUntimedPositions) return this

        // The source can omit punctuation-only syllables from the transliteration.
        return mapIndexed { index, syllable ->
            val phonetic = timed[syllable.start..syllable.end]?.removeFirstOrNull()
                ?: transliteration.getOrNull(index)?.takeIf { useUntimedPositions && it.timing == null }?.text
            if (phonetic.isNullOrEmpty()) syllable else syllable.copy(phonetic = phonetic)
        }
    }

    private fun applyFallbackPhonetics(syncedLyrics: SyncedLyrics): SyncedLyrics {
        val provider = fallbackPhoneticProvider ?: return syncedLyrics
        val processedLines = syncedLyrics.lines.map { line ->
            if (line !is KaraokeLine) return@map line

            // 如果当前行已有任何形式的发音（行级或音节级），则不进行 fallback
            val hasExistingPhonetic = !line.phonetic.isNullOrBlank() ||
                    line.syllables.any { !it.phonetic.isNullOrBlank() }

            if (hasExistingPhonetic) return@map line

            return@map when (provider.phoneticLevel) {
                PhoneticLevel.LINE -> {
                    line.copy(phonetic = provider.getPhonetic(line.syllables.contentToString()))
                }

                PhoneticLevel.SYLLABLE -> {
                    val newSyllables = line.syllables.map { syllable ->
                        syllable.copy(phonetic = provider.getPhonetic(syllable.content))
                    }
                    line.copy(syllables = newSyllables)
                }
            }
        }

        return SyncedLyrics(lines = processedLines)
    }

    /**
     * Parses a list of XmlElement children to extract KaraokeSyllables.
     * This function intelligently handles spacing by checking for `#text` nodes between `<span>` elements.
     */
    private fun parseSyllablesFromChildren(children: List<XmlElement>): List<KaraokeSyllable> {
        val syllables = mutableListOf<KaraokeSyllable>()
        for (i in children.indices) {
            val child = children[i]
            if (child.name != "span" || child.hasRole("x-translation") ||
                child.hasRole("x-bg") || child.hasRole("x-roman")
            ) {
                continue
            }

            val syllable = if (child.rubyType == "container") {
                parseRubySyllable(child)
            } else {
                val start = child.attr("begin")?.parseAsTime() ?: continue
                val end = child.attr("end")?.parseAsTime() ?: continue
                if (child.text.isEmpty() || end < start) continue
                KaraokeSyllable(
                    content = decodeXmlEntities(child.text),
                    start = start,
                    end = end,
                )
            } ?: continue

            val whitespace = children.getOrNull(i + 1)?.takeIf { it.name == "#text" }
            syllables.add(
                if (whitespace == null) syllable
                else syllable.copy(content = syllable.content + decodeXmlEntities(whitespace.text))
            )
        }

        val last = syllables.lastOrNull() ?: return syllables
        syllables[syllables.lastIndex] = last.copy(content = last.content.trimEnd())
        return syllables
    }

    private fun parseRubySyllable(container: XmlElement): KaraokeSyllable? {
        val content = decodeXmlEntities(extractAllText(container))
        if (content.isBlank()) return null

        val bases = container.children.filter { it.rubyType == "base" || it.rubyType == "baseContainer" }
        val annotations = container.children.flatMap { child ->
            when (child.rubyType) {
                "text" -> listOf(child)
                "textContainer" -> child.children.filter { it.rubyType == "text" }
                else -> emptyList()
            }
        }
        val annotationRanges = annotations.mapNotNull { annotation ->
            val start = annotation.attr("begin")?.parseAsTime() ?: return@mapNotNull null
            val end = annotation.attr("end")?.parseAsTime() ?: return@mapNotNull null
            if (end >= start) start..end else null
        }
        val start = container.attr("begin")?.parseAsTime()
            ?: bases.firstNotNullOfOrNull { it.attr("begin")?.parseAsTime() }
            ?: annotationRanges.minOfOrNull { it.first }
            ?: return null
        val end = container.attr("end")?.parseAsTime()
            ?: bases.asReversed().firstNotNullOfOrNull { it.attr("end")?.parseAsTime() }
            ?: annotationRanges.maxOfOrNull { it.last }
            ?: return null
        if (end < start) return null

        return KaraokeSyllable(
            content = content,
            start = start,
            end = end,
            phonetic = decodeXmlEntities(annotations.joinToString("") { it.text }).trim().ifEmpty { null },
        )
    }

    private fun parseMetadata(element: XmlElement): Map<String, KaraokeAlignment> {
        fun findMetadata(elem: XmlElement): XmlElement? {
            if (elem.name == "metadata") return elem
            return elem.children.firstNotNullOfOrNull { findMetadata(it) }
        }

        val metadata = findMetadata(element) ?: return emptyMap()

        return metadata.children
            .filter { it.name.endsWith(":agent") || it.name == "agent" }
            .mapIndexed { index, agent ->
                val id = agent.attributes.find {
                    it.name == "xml:id" || it.name == "id"
                }?.value ?: ""
                id to if (index == 0) KaraokeAlignment.Start else KaraokeAlignment.End
            }.toMap()
    }

    private fun getAlignmentFromAgent(
        element: XmlElement,
        agentAlignments: Map<String, KaraokeAlignment>
    ): KaraokeAlignment {
        val agentId = element.attributes.find { it.name == "ttm:agent" }?.value
        return agentAlignments[agentId] ?: KaraokeAlignment.Start
    }

    private fun findAllPElements(element: XmlElement): List<XmlElement> {
        val pElements = mutableListOf<XmlElement>()
        if (element.name == "p") {
            pElements.add(element)
        }
        element.children.forEach { child ->
            pElements.addAll(findAllPElements(child))
        }
        return pElements
    }
}
