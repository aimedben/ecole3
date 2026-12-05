package com.example.vision

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Custom Arabic pronunciation lexicon, harakat vowelizer, and SSML builder.
 * Ensures exact vowelization (fatha/kasra/damma/shadda/sukun) and explicit IPA phoneme markup
 * for key phrases (such as "مسجل مسبقا" -> "مُسَجَّل مْسَبَّقاً") to eliminate TTS vowel confusion.
 */
data class ArabicLexiconEntry(
    val key: String,
    val vocalized: String,
    val ipa: String? = null
)

data class VoiceCandidateDescriptor(
    val id: String,
    val localeTag: String,
    val quality: Int,
    val latency: Int,
    val isNetworkRequired: Boolean,
    val isInstalled: Boolean
)

class ArabicPronunciationLexicon {

    private val customPhrases = ConcurrentHashMap<String, ArabicLexiconEntry>()
    private val customWords = ConcurrentHashMap<String, ArabicLexiconEntry>()

    init {
        DEFAULT_PHRASE_ENTRIES.forEach { entry ->
            customPhrases[normalizeLookupKey(entry.key)] = entry
        }
        DEFAULT_WORD_ENTRIES.forEach { entry ->
            customWords[normalizeLookupKey(entry.key)] = entry
        }
    }

    /**
     * Registers or overrides a term/phrase at runtime in the active TTS instance lexicon.
     */
    fun registerPronunciationRule(
        term: String,
        vocalized: String,
        ipa: String? = null
    ) {
        val key = normalizeLookupKey(term)
        if (key.isEmpty() || vocalized.isBlank()) return
        val entry = ArabicLexiconEntry(
            key = key,
            vocalized = vocalized.trim(),
            ipa = ipa?.trim()?.takeIf { it.isNotEmpty() }
        )
        if (key.contains(' ')) {
            customPhrases[key] = entry
        } else {
            customWords[key] = entry
        }
    }

    fun getRegisteredPhraseCount(): Int = customPhrases.size + customWords.size

    fun lookupPhrase(text: String): ArabicLexiconEntry? {
        val key = normalizeLookupKey(text)
        if (key.isEmpty()) return null
        return customPhrases[key]
    }

    /**
     * Rewrites unvocalized or partially vocalized Arabic terms into fully diacritized forms
     * using the injected lexicon while preserving student proper names untouched.
     */
    fun applyVocalizedLexicon(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""

        lookupPhrase(trimmed)?.let { entry ->
            val hadEndingBang = trimmed.endsWith("!") || trimmed.endsWith("؟")
            return if (hadEndingBang && !entry.vocalized.endsWith("!") && !entry.vocalized.endsWith("؟")) {
                "${entry.vocalized}${trimmed.last()}"
            } else {
                entry.vocalized
            }
        }

        // Split into clauses to check multi-word phrase matches before falling back to token-by-token
        val clauses = trimmed.split(CLAUSE_SPLIT_REGEX)
        if (clauses.size > 1) {
            val sb = StringBuilder(trimmed.length + 16)
            var cursor = 0
            val matcher = CLAUSE_SPLIT_REGEX.toPattern().matcher(trimmed)
            while (matcher.find()) {
                val clause = trimmed.substring(cursor, matcher.start())
                sb.append(vocalizeClause(clause))
                sb.append(matcher.group())
                cursor = matcher.end()
            }
            if (cursor < trimmed.length) {
                sb.append(vocalizeClause(trimmed.substring(cursor)))
            }
            return sb.toString()
        }

        return vocalizeClause(trimmed)
    }

    private fun vocalizeClause(clause: String): String {
        val leadingWs = clause.takeWhile { it.isWhitespace() }
        val trailingWs = clause.takeLastWhile { it.isWhitespace() }
        val core = clause.trim()
        if (core.isEmpty()) return clause

        lookupPhrase(core)?.let { entry ->
            return "$leadingWs${entry.vocalized}$trailingWs"
        }

        // Token-by-token replacement preserving surrounding punctuation
        val replaced = ARABIC_TOKEN_REGEX.replace(core) { match ->
            val rawToken = match.value
            val normalized = normalizeLookupKey(rawToken)
            customWords[normalized]?.vocalized ?: rawToken
        }
        return "$leadingWs$replaced$trailingWs"
    }

    /**
     * Builds W3C SSML (<speak>...</speak>) with explicit <lang>, <break>, <phoneme alphabet="ipa">,
     * and <sub alias="..."> tags plus exact harakats so the TTS engine renders exact phonemes
     * without ambiguous vowel guessing.
     */
    fun buildArabicSsml(
        text: String,
        localeTag: String = DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE
    ): String {
        val vocalizedFull = applyVocalizedLexicon(text)
        if (vocalizedFull.isBlank()) return ""

        val safeLangTag = escapeXmlAttr(
            localeTag.trim().ifEmpty { DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE }
        )

        lookupPhrase(text)?.let { phraseEntry ->
            val spoken = vocalizeTrailingPunctuation(phraseEntry.vocalized, text.trim())
            val inner = if (!phraseEntry.ipa.isNullOrBlank()) {
                "<phoneme alphabet=\"ipa\" ph=\"${escapeXmlAttr(phraseEntry.ipa)}\">${escapeXmlText(spoken)}</phoneme>"
            } else {
                "<sub alias=\"${escapeXmlAttr(spoken)}\">${escapeXmlText(spoken)}</sub>"
            }
            return "<speak><lang xml:lang=\"$safeLangTag\">$inner</lang></speak>"
        }

        val rawClauses = text.trim().split(CLAUSE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
        if (rawClauses.isEmpty()) return ""

        val ssmlBody = rawClauses.joinToString(separator = "<break time=\"110ms\"/>") { clause ->
            val clauseEntry = lookupPhrase(clause)
            if (clauseEntry != null) {
                val spoken = vocalizeTrailingPunctuation(clauseEntry.vocalized, clause)
                if (!clauseEntry.ipa.isNullOrBlank()) {
                    "<phoneme alphabet=\"ipa\" ph=\"${escapeXmlAttr(clauseEntry.ipa)}\">${escapeXmlText(spoken)}</phoneme>"
                } else {
                    "<sub alias=\"${escapeXmlAttr(spoken)}\">${escapeXmlText(spoken)}</sub>"
                }
            } else {
                formatInlineTokensAsSsml(clause)
            }
        }

        return "<speak><lang xml:lang=\"$safeLangTag\">$ssmlBody</lang></speak>"
    }

    private fun formatInlineTokensAsSsml(clause: String): String {
        val sb = StringBuilder(clause.length * 2)
        var lastEnd = 0
        ARABIC_TOKEN_REGEX.findAll(clause).forEach { match ->
            if (match.range.first > lastEnd) {
                sb.append(escapeXmlText(clause.substring(lastEnd, match.range.first)))
            }
            val token = match.value
            val entry = customWords[normalizeLookupKey(token)]
            if (entry != null) {
                if (!entry.ipa.isNullOrBlank()) {
                    sb.append("<phoneme alphabet=\"ipa\" ph=\"")
                        .append(escapeXmlAttr(entry.ipa))
                        .append("\">")
                        .append(escapeXmlText(entry.vocalized))
                        .append("</phoneme>")
                } else {
                    sb.append("<sub alias=\"")
                        .append(escapeXmlAttr(entry.vocalized))
                        .append("\">")
                        .append(escapeXmlText(entry.vocalized))
                        .append("</sub>")
                }
            } else {
                sb.append(escapeXmlText(token))
            }
            lastEnd = match.range.last + 1
        }
        if (lastEnd < clause.length) {
            sb.append(escapeXmlText(clause.substring(lastEnd)))
        }
        return sb.toString()
    }

    private fun vocalizeTrailingPunctuation(vocalized: String, original: String): String {
        val origTrim = original.trim()
        val last = origTrim.lastOrNull() ?: return vocalized
        return if ((last == '!' || last == '؟') && !vocalized.endsWith(last)) {
            "$vocalized$last"
        } else {
            vocalized
        }
    }

    companion object {
        const val DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE = "ar-XA"

        val HIGH_FIDELITY_ARABIC_TAGS = listOf(
            "ar-xa",
            "ar-sa",
            "ar-ae",
            "ar-eg",
            "ar-dz",
            "ar-ma",
            "ar-tn",
            "ar"
        )

        private val ARABIC_DIACRITICS_REGEX = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
        private val TRAILING_PUNCT_REGEX = Regex("[!?.،؛؟\\s]+$")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val CLAUSE_SPLIT_REGEX = Regex("[,،؛;]+")
        private val ARABIC_TOKEN_REGEX = Regex("[\\u0621-\\u064A\\u064B-\\u065F\\u0670]+")

        private val DEFAULT_PHRASE_ENTRIES = listOf(
            ArabicLexiconEntry(
                key = "مسجل مسبقا",
                vocalized = "مُسَجَّل مْسَبَّقاً",
                ipa = "mu.sadʒ.dʒal msab.ba.qan"
            ),
            ArabicLexiconEntry(
                key = "مرحبا",
                vocalized = "مَرْحَبًا",
                ipa = "mar.ħa.ban"
            ),
            ArabicLexiconEntry(
                key = "بالصحة و الهنا",
                vocalized = "بِالصِّحَّةِ وَالْهَنَا",
                ipa = "bisˤ.sˤiħ.ħa.ti wal.ha.naː"
            ),
            ArabicLexiconEntry(
                key = "بالصحة والهنا",
                vocalized = "بِالصِّحَّةِ وَالْهَنَا",
                ipa = "bisˤ.sˤiħ.ħa.ti wal.ha.naː"
            ),
            ArabicLexiconEntry(
                key = "أهلا وسهلا",
                vocalized = "أَهْلًا وَسَهْلًا",
                ipa = "ʔah.lan wa.sah.lan"
            ),
            ArabicLexiconEntry(
                key = "لا تضحك، توقف عن الضحك",
                vocalized = "لَا تَضْحَكْ، تَوَقَّفْ عَنِ الضَّحِكِ",
                ipa = "laː tadˤ.ħak tawaq.qaf ʕa.ni dˤ.dˤa.ħi.ki"
            ),
            ArabicLexiconEntry(
                key = "ابتسامة جميلة، لكن اثبت لحظة ليتعرف عليك الماسح",
                vocalized = "اِبْتِسَامَةٌ جَمِيلَةٌ، لَكِنِ اثْبُتْ لَحْظَةً لِيَتَعَرَّفَ عَلَيْكَ الْمَاسِحُ",
                ipa = "ib.ti.saː.ma.tun dʒa.miː.la.tun laː.ki.ni θ.but laħ.ðˤa.tan li.ja.ta.ʕar.ra.fa ʕa.laj.ka l.maː.si.ħu"
            ),
            ArabicLexiconEntry(
                key = "توقف عن الضحك قليلا حتى ينجح المسح",
                vocalized = "تَوَقَّفْ عَنِ الضَّحِكِ قَلِيلًا حَتَّى يَنْجَحَ الْمَسْحُ",
                ipa = "ta.waq.qaf ʕa.ni dˤ.dˤa.ħi.ki qa.liː.lan ħat.taː jan.dʒa.ħa l.mas.ħu"
            ),
            ArabicLexiconEntry(
                key = "لا تقلق، اثبت قليلا أمام الكاميرا",
                vocalized = "لَا تَقْلَقْ، اثْبُتْ قَلِيلًا أَمَامَ الْكَامِيرَا",
                ipa = "laː taq.laq iθ.but qa.liː.lan ʔa.maː.ma l.kaː.miː.raː"
            ),
            ArabicLexiconEntry(
                key = "توقف عن الحركة لحظة واحدة وسيتم تسجيلك فورا",
                vocalized = "تَوَقَّفْ عَنِ الْحَرَكَةِ لَحْظَةً وَاحِدَةً وَسَيَتِمُّ تَسْجِيلُكَ فَوْرًا",
                ipa = "ta.waq.qaf ʕa.ni l.ħa.ra.ka.ti laħ.ðˤa.tan waː.ħi.da.tan wa.sa.ja.tim.mu tas.dʒiː.lu.ka faw.ran"
            ),
            ArabicLexiconEntry(
                key = "اهدأ وانظر مباشرة إلى الكاميرا",
                vocalized = "اِهْدَأْ وَانْظُرْ مُبَاشَرَةً إِلَى الْكَامِيرَا",
                ipa = "ih.daʔ wan.ðˤur mu.baː.ʃa.ra.tan ʔi.laː l.kaː.miː.raː"
            )
        )

        private val DEFAULT_WORD_ENTRIES = listOf(
            ArabicLexiconEntry(key = "مسجل", vocalized = "مُسَجَّل", ipa = "mu.sadʒ.dʒal"),
            ArabicLexiconEntry(key = "مسبقا", vocalized = "مْسَبَّقاً", ipa = "msab.ba.qan"),
            ArabicLexiconEntry(key = "مرحبا", vocalized = "مَرْحَبًا", ipa = "mar.ħa.ban"),
            ArabicLexiconEntry(key = "اهلا", vocalized = "أَهْلًا", ipa = "ʔah.lan"),
            ArabicLexiconEntry(key = "بكم", vocalized = "بِكُمْ", ipa = "bi.kum"),
            ArabicLexiconEntry(key = "في", vocalized = "فِي", ipa = "fiː"),
            ArabicLexiconEntry(key = "المدرسة", vocalized = "الْمَدْرَسَةِ", ipa = "al.mad.ra.sa.ti"),
            ArabicLexiconEntry(key = "مدرسة", vocalized = "مَدْرَسَة", ipa = "mad.ra.sa"),
            ArabicLexiconEntry(key = "المطعم", vocalized = "الْمَطْعَمِ", ipa = "al.matˤ.ʕa.mi"),
            ArabicLexiconEntry(key = "مطعم", vocalized = "مَطْعَم", ipa = "matˤ.ʕam"),
            ArabicLexiconEntry(key = "التلميذ", vocalized = "التِّلْمِيذُ", ipa = "at.til.miː.ðu"),
            ArabicLexiconEntry(key = "تلميذ", vocalized = "تِلْمِيذ", ipa = "til.miːð"),
            ArabicLexiconEntry(key = "التلاميذ", vocalized = "التَّلَامِيذُ", ipa = "at.ta.laː.miː.ðu"),
            ArabicLexiconEntry(key = "بنجاح", vocalized = "بِنَجَاحٍ", ipa = "bi.na.dʒaː.ħin"),
            ArabicLexiconEntry(key = "شكرا", vocalized = "شُكْرًا", ipa = "ʃuk.ran"),
            ArabicLexiconEntry(key = "تفضل", vocalized = "تَفَضَّلْ", ipa = "ta.fadˤ.dˤal"),
            ArabicLexiconEntry(key = "صباح", vocalized = "صَبَاحَ", ipa = "sˤa.baː.ħa"),
            ArabicLexiconEntry(key = "مساء", vocalized = "مَسَاءَ", ipa = "ma.saː.ʔa"),
            ArabicLexiconEntry(key = "الخير", vocalized = "الْخَيْرِ", ipa = "al.xaj.ri"),
            ArabicLexiconEntry(key = "الكاميرا", vocalized = "الْكَامِيرَا", ipa = "al.kaː.miː.raː"),
            ArabicLexiconEntry(key = "الماسح", vocalized = "الْمَاسِحُ", ipa = "al.maː.si.ħu"),
            ArabicLexiconEntry(key = "الحضور", vocalized = "الْحُضُورُ", ipa = "al.ħu.dˤuː.ru"),
            ArabicLexiconEntry(key = "اليوم", vocalized = "الْيَوْمَ", ipa = "al.jaw.ma")
        )

        fun normalizeLookupKey(input: String): String {
            return input
                .replace(ARABIC_DIACRITICS_REGEX, "")
                .replace('أ', 'ا')
                .replace('إ', 'ا')
                .replace('آ', 'ا')
                .replace('ى', 'ي')
                .replace(TRAILING_PUNCT_REGEX, "")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
        }

        fun escapeXmlText(value: String): String {
            return buildString(value.length + 8) {
                for (ch in value) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        else -> append(ch)
                    }
                }
            }
        }

        fun escapeXmlAttr(value: String): String {
            return buildString(value.length + 8) {
                for (ch in value) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        '"' -> append("&quot;")
                        '\'' -> append("&apos;")
                        else -> append(ch)
                    }
                }
            }
        }

        /**
         * Selects both the highest-fidelity voice (prioritizing high-fidelity locales such as
         * ar-XA / ar-SA / ar-AE + High/Very-High quality + Network neural voices when online)
         * and the best installed offline voice for transparent fallback without network lag.
         */
        fun selectPrimaryAndOfflineVoices(
            candidates: List<VoiceCandidateDescriptor>,
            langPrefix: String,
            preferredTags: List<String>,
            networkAvailable: Boolean
        ): Pair<VoiceCandidateDescriptor?, VoiceCandidateDescriptor?> {
            val matching = candidates.filter { cand ->
                val tag = cand.localeTag.lowercase(Locale.US)
                (tag == langPrefix || tag.startsWith("$langPrefix-")) && cand.isInstalled
            }
            if (matching.isEmpty()) return null to null

            fun tagRank(localeTag: String): Int {
                val tag = localeTag.lowercase(Locale.US)
                val idx = preferredTags.indexOfFirst { pref -> tag == pref || tag.startsWith("$pref-") }
                return if (idx >= 0) preferredTags.size - idx else 0
            }

            fun isHighQualityDescriptor(cand: VoiceCandidateDescriptor): Boolean {
                val lowerId = cand.id.lowercase(Locale.US)
                return cand.quality >= 400 ||
                    "network" in lowerId ||
                    "neural" in lowerId ||
                    "wavenet" in lowerId ||
                    "hq" in lowerId
            }

            val offlineComparator = compareBy<VoiceCandidateDescriptor>(
                { tagRank(it.localeTag) },
                { it.quality >= 400 },
                { it.quality >= 300 },
                { it.quality },
                { -it.latency }
            )

            val offlineBest = matching
                .filter { !it.isNetworkRequired }
                .maxWithOrNull(offlineComparator)

            val primaryComparator = compareBy<VoiceCandidateDescriptor>(
                // Strictly enforce regional high-fidelity locale tier first (e.g. ar-XA > ar-SA > ar-AE)
                { tagRank(it.localeTag) },
                // Prefer High / Very-High quality voices (Network / Neural when online, offline when disconnected)
                { isHighQualityDescriptor(it) },
                { if (networkAvailable) it.isNetworkRequired else !it.isNetworkRequired },
                { it.quality },
                { -it.latency }
            )

            val onlineEligible = if (networkAvailable) matching else matching.filter { !it.isNetworkRequired }
            val primaryBest = onlineEligible.maxWithOrNull(primaryComparator) ?: offlineBest

            return primaryBest to offlineBest
        }
    }
}
