package com.example.data.local

import com.example.data.local.entity.SchoolClassEntity
import com.example.data.local.entity.StudentEntity
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Pure-Kotlin lightweight extractor for school student rosters in PDF (FlateDecode + ToUnicode CMap)
 * and delimited CSV/TSV text files.
 *
 * Uses official student IDs (e.g. 16-digit `رقم التعريف` / `reference_id` / `matricule`) as
 * canonical `studentUid` so vectors can always be stored, loaded, and attributed by Reference ID.
 */
object PdfRosterParser {

    private val REF_ID_REGEX = Regex("^\\d{8,20}$")
    private val DATE_REGEX = Regex("\\d{2,4}[-/]\\d{2}[-/]\\d{2,4}")
    private val ARABIC_CHAR_REGEX = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\uFB50-\\uFDFF\\uFE70-\\uFEFF]")
    private val YEAR_KEYWORDS = listOf("أول", "ثان", "ثالث", "رابع", "تحضير", "1AM", "2AM", "3AM", "4AM", "CP", "CE1", "CE2", "CM1", "CM2")

    private val CLASS_PALETTE = longArrayOf(
        0xFF3B82F6L,
        0xFF22C55EL,
        0xFF06B6D4L,
        0xFFF59E0BL,
        0xFF8B5CF6L,
        0xFFEC4899L,
        0xFF14B8A6L
    )

    private data class PdfTextItem(
        val x: Float,
        val y: Float,
        val text: String
    )

    fun parsePdfBytes(pdfBytes: ByteArray): ParsedSchoolDb? {
        if (pdfBytes.size < 16) return null
        val header = String(pdfBytes, 0, minOf(16, pdfBytes.size), Charsets.ISO_8859_1)
        if (!header.startsWith("%PDF-")) return null

        val rawText = String(pdfBytes, Charsets.ISO_8859_1)
        val streams = extractStreams(rawText)
        if (streams.isEmpty()) return null

        val decompressedStreams = streams.mapNotNull { chunk ->
            decompressStreamOrRaw(chunk)
        }
        if (decompressedStreams.isEmpty()) return null

        val cmap = HashMap<Int, String>(256)
        val contentStreams = ArrayList<String>()

        for (dec in decompressedStreams) {
            if (dec.contains("beginbfchar") || dec.contains("beginbfrange")) {
                parseToUnicodeCMap(dec, cmap)
            } else if (dec.contains("BT") && dec.contains("ET")) {
                contentStreams.add(dec)
            }
        }
        if (contentStreams.isEmpty()) return null

        val leftRows = ArrayList<List<String>>()
        val rightRows = ArrayList<List<String>>()

        for (content in contentStreams) {
            val items = parseBtTextItems(content, cmap)
            if (items.isEmpty()) continue

            // Cluster by baseline Y coordinate (within 6.5 pt tolerance)
            val rows = ArrayList<Pair<Float, MutableList<PdfTextItem>>>()
            for (item in items) {
                val match = rows.firstOrNull { kotlin.math.abs(it.first - item.y) <= 6.5f }
                if (match != null) {
                    match.second.add(item)
                } else {
                    rows.add(item.y to mutableListOf(item))
                }
            }

            rows.sortByDescending { it.first }
            for ((_, cols) in rows) {
                cols.sortByDescending { it.x } // RTL visual column order (reference ID is rightmost)
                val texts = cols.map { it.text.trim() }.filter { it.isNotEmpty() }
                if (texts.isEmpty()) continue

                val hasRefId = texts.any { REF_ID_REGEX.matches(it) }
                if (hasRefId) {
                    leftRows.add(texts)
                } else {
                    val isHeader = texts.any {
                        it.contains("السنة") || it.contains("القسم") || it.contains("رقم التعريف")
                    }
                    val hasYear = texts.any { cell -> YEAR_KEYWORDS.any { kw -> cell.contains(kw) } }
                    if (!isHeader && hasYear) {
                        rightRows.add(texts)
                    }
                }
            }
        }

        if (leftRows.isEmpty()) return null

        val students = ArrayList<StudentEntity>(leftRows.size)
        val classesMap = LinkedHashMap<String, SchoolClassEntity>()
        val alignRight = rightRows.isNotEmpty()
        var excludedNonHalfBoard = 0
        val avatarPalette = longArrayOf(0xFF5E4CE6L, 0xFF3B82F6L, 0xFF10B981L, 0xFFF59E0BL, 0xFFEC4899L)

        leftRows.forEachIndexed { idx, rowCols ->
            val refId = rowCols.firstOrNull { REF_ID_REGEX.matches(it) } ?: return@forEachIndexed
            val cleanCols = rowCols.filter { it != refId && !DATE_REGEX.matches(it) }
            val rightCols = if (alignRight && idx < rightRows.size) rightRows[idx] else emptyList()

            if ((cleanCols + rightCols).any { isExcludedNonHalfBoardRegime(it) }) {
                excludedNonHalfBoard++
                return@forEachIndexed
            }

            val genderCell = cleanCols.firstOrNull {
                it.contains("ذكر") || it.contains("أنثى") ||
                    it.equals("M", ignoreCase = true) || it.equals("F", ignoreCase = true)
            }
            val gender = if (genderCell != null && (genderCell.contains("أنثى") || genderCell.equals("F", ignoreCase = true))) {
                "F"
            } else {
                "M"
            }

            val nameCandidates = cleanCols.filter { it != genderCell && !isHalfBoardRegime(it) }
            val lastName = nameCandidates.getOrNull(0).orEmpty().trim()
            val firstName = nameCandidates.getOrNull(1).orEmpty().trim()
            val fullName = StudentEntity.composeFullName(firstName, lastName, refId)

            val (level, className) = resolveClassFromColumns(rightCols.ifEmpty { cleanCols })

            if (className !in classesMap) {
                classesMap[className] = SchoolClassEntity(
                    id = classesMap.size + 1,
                    name = className,
                    level = level,
                    teacherName = "",
                    colorHex = CLASS_PALETTE[classesMap.size % CLASS_PALETTE.size]
                )
            }

            students.add(
                StudentEntity(
                    id = students.size + 1,
                    studentUid = refId,
                    firstName = firstName,
                    lastName = lastName,
                    fullName = fullName,
                    className = className,
                    gender = gender,
                    isActive = true,
                    avatarColorHex = avatarPalette[students.size % avatarPalette.size],
                    badgeCode = refId,
                    biometricConsent = true
                )
            )
        }

        if (students.isEmpty()) return null
        return ParsedSchoolDb(
            classes = classesMap.values.toList(),
            students = students,
            attendance = emptyList(),
            excludedNonHalfBoardCount = excludedNonHalfBoard
        )
    }

    fun parseCsvRoster(rawText: String): ParsedSchoolDb? {
        val cleaned = rawText.removePrefix("\uFEFF")
        var lines = cleaned.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.firstOrNull()?.startsWith("sep=", ignoreCase = true) == true) {
            lines = lines.drop(1)
        }
        if (lines.size < 2) return null

        val delimiter = when {
            lines.first().count { it == ';' } >= lines.first().count { it == ',' } && lines.first().contains(';') -> ';'
            lines.first().contains('\t') -> '\t'
            else -> ','
        }
        val headers = splitCsvLine(lines.first(), delimiter).map { normalizeHeader(it) }
        val refIdx = findHeaderIndex(headers, listOf("referenceid", "studentuid", "ideleve", "matricule", "uid", "ref", "رقمالتعريف"))
        val firstIdx = findHeaderIndex(headers, listOf("firstname", "prenom", "الاسم"))
        val lastIdx = findHeaderIndex(headers, listOf("lastname", "nom", "اللقب"))
        val fullIdx = findHeaderIndex(headers, listOf("fullname", "nomcomplet", "eleve", "studentname", "name"))
        val yearIdx = findHeaderIndex(headers, listOf("السنة", "سنة", "niveau", "level", "year", "annee"))
        val classIdx = findHeaderIndex(headers, listOf("classname", "classe", "class", "القسم", "قسم"))
        val genderIdx = findHeaderIndex(headers, listOf("gender", "sexe", "genre", "الجنس"))
        val badgeIdx = findHeaderIndex(headers, listOf("badgecode", "badge", "qrcode", "code"))
        val regimeIdx = findHeaderIndex(
            headers,
            listOf("نظامالتمدرس", "نظامتمدرس", "التمدرس", "regimescolaire", "regime", "pension")
        )

        if (refIdx < 0 && fullIdx < 0 && firstIdx < 0 && lastIdx < 0) return null

        val students = ArrayList<StudentEntity>()
        val classesMap = LinkedHashMap<String, SchoolClassEntity>()
        val usedRefs = HashSet<String>()
        var excludedNonHalfBoard = 0
        val avatarPalette = longArrayOf(0xFF5E4CE6L, 0xFF3B82F6L, 0xFF10B981L, 0xFFF59E0BL, 0xFFEC4899L)

        for (i in 1 until lines.size) {
            val cols = splitCsvLine(lines[i], delimiter)
            if (cols.isEmpty() || cols.all { it.isBlank() }) continue
            val refId = if (refIdx >= 0) cols.getOrNull(refIdx)?.trim().orEmpty() else ""
            val first = if (firstIdx >= 0) cols.getOrNull(firstIdx)?.trim().orEmpty() else ""
            val last = if (lastIdx >= 0) cols.getOrNull(lastIdx)?.trim().orEmpty() else ""
            val rawFull = if (fullIdx >= 0) cols.getOrNull(fullIdx)?.trim().orEmpty() else ""
            val split = StudentEntity.splitFullName(rawFull)
            val resolvedFirst = first.ifEmpty { split.first }
            val resolvedLast = last.ifEmpty { split.second }
            val composed = StudentEntity.composeFullName(resolvedFirst, resolvedLast, rawFull)
            if (composed.isBlank() && refId.isBlank()) continue

            if (regimeIdx >= 0) {
                val regimeRaw = cols.getOrNull(regimeIdx)?.trim().orEmpty()
                if (regimeRaw.isNotBlank() && !isHalfBoardRegime(regimeRaw)) {
                    excludedNonHalfBoard++
                    continue
                }
            }

            val yearRaw = if (yearIdx >= 0) cols.getOrNull(yearIdx)?.trim().orEmpty() else ""
            val sectionRaw = if (classIdx >= 0) cols.getOrNull(classIdx)?.trim().orEmpty() else ""
            val resolvedLevel = resolveLevelFromYear(yearRaw)
            val clsName = resolveCombinedClassName(resolvedLevel, sectionRaw)

            val rawGender = if (genderIdx >= 0) cols.getOrNull(genderIdx)?.trim().orEmpty() else ""
            val gender = if (rawGender.equals("F", true) || rawGender.contains("fill", true) || rawGender.contains("أنثى") || rawGender.contains("انثى")) {
                "F"
            } else if (rawGender.equals("M", true) || rawGender.contains("gar", true) || rawGender.contains("ذكر")) {
                "M"
            } else {
                "F"
            }
            val normalizedRef = StudentEntity.normalizeReferenceId(refId)
            val rawBadge = if (badgeIdx >= 0) cols.getOrNull(badgeIdx)?.trim().orEmpty() else ""
            val finalRef = normalizedRef.ifBlank {
                rawBadge.ifBlank {
                    StudentEntity.generateNumericReferenceId(
                        gender = gender,
                        existingIds = usedRefs,
                        seedIndex = students.size + 1
                    )
                }
            }
            usedRefs.add(finalRef)
            val badge = rawBadge.ifBlank { finalRef }

            if (clsName !in classesMap) {
                val lvl = resolvedLevel.ifBlank { clsName.substringBefore(" ").ifBlank { "1AM" } }
                classesMap[clsName] = SchoolClassEntity(
                    id = classesMap.size + 1,
                    name = clsName,
                    level = lvl,
                    teacherName = "",
                    colorHex = CLASS_PALETTE[classesMap.size % CLASS_PALETTE.size]
                )
            }

            students.add(
                StudentEntity(
                    id = students.size + 1,
                    studentUid = finalRef,
                    firstName = resolvedFirst,
                    lastName = resolvedLast,
                    fullName = composed.ifBlank { finalRef },
                    className = clsName,
                    gender = gender,
                    isActive = true,
                    avatarColorHex = avatarPalette[students.size % avatarPalette.size],
                    badgeCode = badge,
                    biometricConsent = true
                )
            )
        }

        if (students.isEmpty()) return null
        return ParsedSchoolDb(
            classes = classesMap.values.toList(),
            students = students,
            attendance = emptyList(),
            excludedNonHalfBoardCount = excludedNonHalfBoard
        )
    }

    private fun isHalfBoardRegime(rawRegime: String): Boolean {
        val norm = rawRegime.trim().lowercase().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return false
        return norm.contains("نصف داخل") ||
            norm.contains("demi") ||
            norm.contains("half-board") ||
            norm.contains("half board") ||
            norm == "dp" ||
            norm == "d.p"
    }

    private fun isExcludedNonHalfBoardRegime(rawCell: String): Boolean {
        val norm = rawCell.trim().lowercase().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return false
        if (isHalfBoardRegime(norm)) return false
        return norm.contains("خارجي") ||
            norm.contains("externe") ||
            norm.contains("extérieur") ||
            norm.contains("exterieur") ||
            (norm.contains("داخلي") && !norm.contains("نصف"))
    }

    private fun resolveLevelFromYear(yearRaw: String): String {
        val clean = yearRaw.trim()
        if (clean.isEmpty()) return ""
        return when {
            clean.contains("أول") || clean.contains("اول") || clean == "1" -> "1AM"
            clean.contains("ثان") || clean == "2" -> "2AM"
            clean.contains("ثالث") || clean == "3" -> "3AM"
            clean.contains("رابع") || clean == "4" -> "4AM"
            clean.contains("تحضير") -> "تحضيري"
            else -> clean
        }
    }

    private fun resolveCombinedClassName(resolvedLevel: String, sectionRaw: String): String {
        val sec = sectionRaw.trim()
        if (sec.isEmpty()) return resolvedLevel.ifBlank { "1AM 1" }
        if (resolvedLevel.isEmpty()) return sec
        val alreadyHasLevel = sec.startsWith(resolvedLevel, ignoreCase = true) ||
            YEAR_KEYWORDS.any { sec.contains(it, ignoreCase = true) }
        return if (alreadyHasLevel) sec else "$resolvedLevel $sec"
    }

    private fun resolveClassFromColumns(cols: List<String>): Pair<String, String> {
        val levelCell = cols.firstOrNull { cell -> YEAR_KEYWORDS.any { cell.contains(it) } }.orEmpty()
        val sectionCell = cols.firstOrNull { it.matches(Regex("\\d{1,2}")) }.orEmpty()
        val level = when {
            levelCell.contains("أول") -> "1AM"
            levelCell.contains("ثان") -> "2AM"
            levelCell.contains("ثالث") -> "3AM"
            levelCell.contains("رابع") -> "4AM"
            levelCell.isNotBlank() -> levelCell.substringBefore(" ")
            else -> "1AM"
        }
        val className = if (sectionCell.isNotBlank()) "$level $sectionCell" else level
        return level to className
    }

    private fun extractStreams(rawPdf: String): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        var idx = 0
        while (idx < rawPdf.length) {
            val sStart = rawPdf.indexOf("stream", idx)
            if (sStart < 0) break
            var dataStart = sStart + 6
            if (dataStart < rawPdf.length && rawPdf[dataStart] == '\r') dataStart++
            if (dataStart < rawPdf.length && rawPdf[dataStart] == '\n') {
                dataStart++
            } else {
                idx = sStart + 6
                continue
            }
            val sEnd = rawPdf.indexOf("endstream", dataStart)
            if (sEnd < 0) break
            var trimmedEnd = sEnd
            if (trimmedEnd > dataStart && rawPdf[trimmedEnd - 1] == '\n') trimmedEnd--
            if (trimmedEnd > dataStart && rawPdf[trimmedEnd - 1] == '\r') trimmedEnd--
            if (trimmedEnd > dataStart) {
                result.add(rawPdf.substring(dataStart, trimmedEnd).toByteArray(Charsets.ISO_8859_1))
            }
            idx = sEnd + 9
        }
        return result
    }

    private fun decompressStreamOrRaw(chunk: ByteArray): String? {
        val inflater = Inflater()
        val decompressed = runCatching {
            inflater.setInput(chunk)
            val out = ByteArrayOutputStream(chunk.size * 2)
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, count)
                }
            }
            out.toByteArray().takeIf { it.isNotEmpty() }?.toString(Charsets.ISO_8859_1)
        }.getOrNull()
        inflater.end()
        if (decompressed != null) return decompressed

        val asText = chunk.toString(Charsets.ISO_8859_1)
        return if (asText.contains("beginbfchar") || asText.contains("BT")) asText else null
    }

    private fun parseToUnicodeCMap(dec: String, outMap: MutableMap<Int, String>) {
        val bfCharRegex = Regex("beginbfchar\\s*(.*?)\\s*endbfchar", RegexOption.DOT_MATCHES_ALL)
        val pairRegex = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
        bfCharRegex.findAll(dec).forEach { blk ->
            pairRegex.findAll(blk.groupValues[1]).forEach { m ->
                val src = m.groupValues[1].toIntOrNull(16) ?: return@forEach
                outMap[src] = decodeUtf16Hex(m.groupValues[2])
            }
        }

        val bfRangeRegex = Regex("beginbfrange\\s*(.*?)\\s*endbfrange", RegexOption.DOT_MATCHES_ALL)
        val rangeSingleRegex = Regex("^\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
        val rangeArrayRegex = Regex("^\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*\\[(.*?)]")
        val hexTokenRegex = Regex("<([0-9A-Fa-f]+)>")

        bfRangeRegex.findAll(dec).forEach { blk ->
            blk.groupValues[1].lineSequence().forEach { line ->
                val m1 = rangeSingleRegex.find(line)
                if (m1 != null) {
                    val s0 = m1.groupValues[1].toIntOrNull(16) ?: return@forEach
                    val s1 = m1.groupValues[2].toIntOrNull(16) ?: return@forEach
                    val dstHex = m1.groupValues[3]
                    if (dstHex.length >= 4) {
                        val prefix = if (dstHex.length > 4) decodeUtf16Hex(dstHex.dropLast(4)) else ""
                        val d0 = dstHex.takeLast(4).toIntOrNull(16) ?: 0
                        for (k in s0..s1) {
                            outMap[k] = prefix + Char(d0 + (k - s0))
                        }
                    }
                } else {
                    val m2 = rangeArrayRegex.find(line)
                    if (m2 != null) {
                        val s0 = m2.groupValues[1].toIntOrNull(16) ?: return@forEach
                        val s1 = m2.groupValues[2].toIntOrNull(16) ?: return@forEach
                        val vals = hexTokenRegex.findAll(m2.groupValues[3]).map { it.groupValues[1] }.toList()
                        for ((idx, k) in (s0..s1).withIndex()) {
                            if (idx < vals.size) {
                                outMap[k] = decodeUtf16Hex(vals[idx])
                            }
                        }
                    }
                }
            }
        }
    }

    private fun decodeUtf16Hex(hex: String): String {
        val sb = StringBuilder(hex.length / 4)
        var i = 0
        while (i + 4 <= hex.length) {
            val code = hex.substring(i, i + 4).toIntOrNull(16) ?: 0x20
            sb.append(Char(code))
            i += 4
        }
        return sb.toString()
    }

    private fun parseBtTextItems(dec: String, cmap: Map<Int, String>): List<PdfTextItem> {
        val items = ArrayList<PdfTextItem>()
        val btRegex = Regex("BT(.*?)ET", RegexOption.DOT_MATCHES_ALL)
        val tmRegex = Regex("[\\d.-]+\\s+[\\d.-]+\\s+[\\d.-]+\\s+[\\d.-]+\\s+([\\d.-]+)\\s+([\\d.-]+)\\s+Tm")
        val opRegex = Regex("<([0-9A-Fa-f]+)>\\s*Tj|\\(([^)]*)\\)\\s*Tj|\\[(.*?)]\\s*TJ", RegexOption.DOT_MATCHES_ALL)
        val subRegex = Regex("<([0-9A-Fa-f]+)>|\\(([^)]*)\\)")

        btRegex.findAll(dec).forEach { btMatch ->
            val bt = btMatch.groupValues[1]
            val tm = tmRegex.find(bt) ?: return@forEach
            val x = tm.groupValues[1].toFloatOrNull() ?: return@forEach
            val y = tm.groupValues[2].toFloatOrNull() ?: return@forEach
            val sb = StringBuilder()

            opRegex.findAll(bt).forEach { op ->
                val hexTj = op.groupValues[1]
                val litTj = op.groupValues[2]
                val arrTj = op.groupValues[3]
                when {
                    hexTj.isNotEmpty() -> appendMappedHex(hexTj, cmap, sb)
                    litTj.isNotEmpty() -> sb.append(litTj)
                    arrTj.isNotEmpty() -> {
                        subRegex.findAll(arrTj).forEach { sub ->
                            val subHex = sub.groupValues[1]
                            val subLit = sub.groupValues[2]
                            if (subHex.isNotEmpty()) appendMappedHex(subHex, cmap, sb)
                            else if (subLit.isNotEmpty()) sb.append(subLit)
                        }
                    }
                }
            }

            var txt = sb.toString().trim()
            if (txt.isNotEmpty()) {
                if (ARABIC_CHAR_REGEX.containsMatchIn(txt)) {
                    txt = txt.reversed().replace(Regex("\\s+"), " ").trim()
                }
                items.add(PdfTextItem(x = x, y = y, text = txt))
            }
        }
        return items
    }

    private fun appendMappedHex(hex: String, cmap: Map<Int, String>, sb: StringBuilder) {
        var i = 0
        while (i + 4 <= hex.length) {
            val gid = hex.substring(i, i + 4).toIntOrNull(16)
            if (gid != null) {
                sb.append(cmap[gid] ?: "")
            }
            i += 4
        }
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '"') {
                if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                    cur.append('"')
                    i += 2
                    continue
                }
                inQuotes = !inQuotes
            } else if (c == delimiter && !inQuotes) {
                out.add(cur.toString().trim())
                cur.setLength(0)
            } else {
                cur.append(c)
            }
            i++
        }
        out.add(cur.toString().trim())
        return out
    }

    private fun normalizeHeader(raw: String): String =
        raw.removePrefix("\uFEFF")
            .trim()
            .lowercase()
            .replace("_", "")
            .replace("-", "")
            .replace(" ", "")
            .replace("é", "e")
            .replace("è", "e")

    private fun findHeaderIndex(headers: List<String>, candidates: List<String>): Int {
        for (c in candidates) {
            val exact = headers.indexOfFirst { it == c }
            if (exact >= 0) return exact
        }
        for (c in candidates) {
            val partial = headers.indexOfFirst { it.contains(c) }
            if (partial >= 0) return partial
        }
        return -1
    }
}
