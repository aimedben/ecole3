package com.example.data.local

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.data.local.entity.AttendanceEntity
import com.example.data.local.entity.SchoolClassEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.security.EncryptedBackupEnvelope
import com.example.vision.FaceRecognitionEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DbImportMode {
    /** Non-destructive: merges/updates students & attendance by Reference ID without losing existing data. */
    MERGE,
    /** Replaces the local database tables with the uploaded files. */
    REPLACE
}

enum class VectorMatchReason {
    EXACT_REFERENCE_ID,
    BADGE_CODE,
    NAME_MATCH,
    MANUAL,
    UNMATCHED
}

data class DecodedFaceVectorRecord(
    val studentUid: String,
    val studentId: Int,
    val firstName: String = "",
    val lastName: String = "",
    val fullName: String,
    val className: String,
    val badgeCode: String,
    val biometricConsent: Boolean,
    val modelVersion: String,
    val embeddingDimension: Int,
    val vector: FloatArray,
    val faceEnrolledAt: Long?
) {
    val referenceId: String get() = StudentEntity.normalizeReferenceId(studentUid)
}

data class VectorAttributionItem(
    val vectorIndex: Int,
    val record: DecodedFaceVectorRecord,
    val targetStudentUid: String? = null,
    val targetStudentName: String? = null,
    val targetStudentClass: String? = null,
    val matchReason: VectorMatchReason = VectorMatchReason.UNMATCHED
) {
    val isAttributed: Boolean get() = !targetStudentUid.isNullOrBlank()
}

data class DualDbExportResult(
    val folderDisplayPath: String,
    val databaseFileDisplay: String,
    val visagesFileDisplay: String,
    val classesCount: Int,
    val studentsCount: Int,
    val attendanceCount: Int,
    val faceVectorCount: Int,
    val skippedUnreadableFaces: Int
)

data class DualDbImportResult(
    val hasSchoolDatabase: Boolean,
    val hasFacesDatabase: Boolean,
    val importedClassesCount: Int,
    val importedStudentsCount: Int,
    val importedAttendanceCount: Int,
    val attachedFacesCount: Int,
    val skippedIncompatibleFaces: Int,
    val unmatchedFacesCount: Int = 0
)

data class ParsedSchoolDb(
    val classes: List<SchoolClassEntity>,
    val students: List<StudentEntity>,
    val attendance: List<AttendanceEntity>,
    val excludedNonHalfBoardCount: Int = 0
)

data class ParsedFacesDb(
    val vectors: List<DecodedFaceVectorRecord>,
    val skippedIncompatibleCount: Int
)

data class DualDbUploadInspection(
    val schoolDbUri: Uri? = null,
    val schoolFileName: String? = null,
    val parsedSchool: ParsedSchoolDb? = null,
    val facesDbUri: Uri? = null,
    val facesFileName: String? = null,
    val parsedFaces: ParsedFacesDb? = null,
    val unrecognizedFilesCount: Int = 0,
    val importMode: DbImportMode = DbImportMode.MERGE,
    val vectorAttributions: List<VectorAttributionItem> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val pendingEncryptedArchiveRaw: String? = null,
    val pendingEncryptedFileName: String? = null,
    val candidateStudents: List<StudentEntity> = emptyList()
) {
    val hasSchoolDb: Boolean get() = parsedSchool != null
    val hasFacesDb: Boolean get() = parsedFaces != null
    val hasPendingEncryptedArchive: Boolean get() = !pendingEncryptedArchiveRaw.isNullOrBlank()
    val hasAnyValidDb: Boolean get() = hasSchoolDb || hasFacesDb
    val classesCount: Int get() = parsedSchool?.classes?.size ?: 0
    val studentsCount: Int get() = parsedSchool?.students?.size ?: 0
    val attendanceCount: Int get() = parsedSchool?.attendance?.size ?: 0
    val excludedNonHalfBoardCount: Int get() = parsedSchool?.excludedNonHalfBoardCount ?: 0
    val faceVectorsCount: Int get() = parsedFaces?.vectors?.size ?: 0
    val skippedIncompatibleFacesCount: Int get() = parsedFaces?.skippedIncompatibleCount ?: 0
    val attributedVectorsCount: Int get() = vectorAttributions.count { it.isAttributed }
    val unmatchedVectorsCount: Int get() = vectorAttributions.count { !it.isAttributed }
}

object DualDatabaseStorage {

    const val SUBFOLDER_NAME = "ecole"
    const val DATABASE_FILE_NAME = "database.db"
    const val VISAGES_FILE_NAME = "visages.db"
    const val EXPORT_SCHEMA_VERSION = "2"
    const val SQLITE_MIME_TYPE = "application/x-sqlite3"

    private val SQLITE_MAGIC = "SQLite format 3".toByteArray(Charsets.US_ASCII)
    private val CLASS_PALETTE = longArrayOf(
        0xFF3B82F6L,
        0xFF22C55EL,
        0xFF06B6D4L,
        0xFFF59E0BL,
        0xFF8B5CF6L,
        0xFFEC4899L,
        0xFF14B8A6L
    )
    private val AVATAR_PALETTE = longArrayOf(
        0xFF5E4CE6L,
        0xFF3B82F6L,
        0xFF10B981L,
        0xFFF59E0BL,
        0xFFEC4899L
    )

    fun publicFolderDisplayPath(): String =
        "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME"

    fun encodeFloatArrayToBlob(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
        for (value in vector) {
            buffer.putFloat(value)
        }
        return buffer.array()
    }

    fun decodeBlobToFloatArray(blob: ByteArray): FloatArray? {
        if (blob.isEmpty() || blob.size % Float.SIZE_BYTES != 0) return null
        val count = blob.size / Float.SIZE_BYTES
        val buffer = ByteBuffer.wrap(blob).order(ByteOrder.BIG_ENDIAN)
        val out = FloatArray(count) { buffer.getFloat() }
        return if (out.all { it.isFinite() }) out else null
    }

    fun encodeFloatArrayToJson(vector: FloatArray): String =
        buildString(vector.size * 10) {
            append('[')
            for (i in vector.indices) {
                if (i > 0) append(',')
                val clean = if (vector[i].isFinite()) vector[i] else 0f
                append(clean)
            }
            append(']')
        }

    fun decodeJsonToFloatArray(jsonText: String): FloatArray? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        if (inner.isEmpty()) return FloatArray(0)
        val parts = inner.split(',')
        val result = FloatArray(parts.size)
        for (i in parts.indices) {
            val parsed = parts[i].trim().toFloatOrNull() ?: return null
            if (!parsed.isFinite()) return null
            result[i] = parsed
        }
        return result
    }

    /**
     * Automatically attributes every loaded face vector to a student using the student's
     * Reference ID (`studentUid`) first, then `badgeCode`, then normalized `fullName`.
     */
    fun autoAttributeVectors(
        vectors: List<DecodedFaceVectorRecord>,
        candidateStudents: List<StudentEntity>,
        existingOverrides: Map<Int, String> = emptyMap()
    ): List<VectorAttributionItem> {
        if (vectors.isEmpty()) return emptyList()

        val byRefId = HashMap<String, StudentEntity>(candidateStudents.size * 2)
        val byBadge = HashMap<String, StudentEntity>(candidateStudents.size)
        val byName = HashMap<String, StudentEntity>(candidateStudents.size * 2)

        for (stu in candidateStudents) {
            val normRef = StudentEntity.normalizeReferenceId(stu.studentUid)
            if (normRef.isNotEmpty()) {
                byRefId.putIfAbsent(normRef, stu)
            }
            val normBadge = stu.badgeCode.trim()
            if (normBadge.isNotEmpty()) {
                byBadge.putIfAbsent(normBadge, stu)
            }
            val normFull = VectorBundleStorage.normalizeMatchKey(stu.displayFullName)
            if (normFull.isNotEmpty()) {
                byName.putIfAbsent(normFull, stu)
            }
            val flipped = VectorBundleStorage.normalizeMatchKey(
                listOf(stu.resolvedLastName, stu.resolvedFirstName)
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
            )
            if (flipped.isNotEmpty()) {
                byName.putIfAbsent(flipped, stu)
            }
        }

        return vectors.mapIndexed { idx, rec ->
            val overrideUid = existingOverrides[idx]?.let { StudentEntity.normalizeReferenceId(it) }
            if (!overrideUid.isNullOrEmpty()) {
                val target = byRefId[overrideUid]
                if (target != null) {
                    return@mapIndexed VectorAttributionItem(
                        vectorIndex = idx,
                        record = rec,
                        targetStudentUid = target.referenceId,
                        targetStudentName = target.displayFullName,
                        targetStudentClass = target.className,
                        matchReason = VectorMatchReason.MANUAL
                    )
                }
            }

            val ref = StudentEntity.normalizeReferenceId(rec.studentUid)
            val badge = rec.badgeCode.trim()
            val nameKey = VectorBundleStorage.normalizeMatchKey(
                StudentEntity.composeFullName(rec.firstName, rec.lastName, rec.fullName)
            )
            val flippedKey = VectorBundleStorage.normalizeMatchKey(
                listOf(rec.lastName, rec.firstName).filter { it.isNotBlank() }.joinToString(" ")
            )

            val (matched, reason) = when {
                ref.isNotEmpty() && byRefId[ref] != null ->
                    byRefId[ref] to VectorMatchReason.EXACT_REFERENCE_ID
                badge.isNotEmpty() && byBadge[badge] != null ->
                    byBadge[badge] to VectorMatchReason.BADGE_CODE
                nameKey.isNotEmpty() && byName[nameKey] != null ->
                    byName[nameKey] to VectorMatchReason.NAME_MATCH
                flippedKey.isNotEmpty() && byName[flippedKey] != null ->
                    byName[flippedKey] to VectorMatchReason.NAME_MATCH
                else -> null to VectorMatchReason.UNMATCHED
            }

            VectorAttributionItem(
                vectorIndex = idx,
                record = rec,
                targetStudentUid = matched?.referenceId,
                targetStudentName = matched?.displayFullName,
                targetStudentClass = matched?.className,
                matchReason = reason
            )
        }
    }

    fun buildCandidatePool(
        existingStudents: List<StudentEntity>,
        parsedSchool: ParsedSchoolDb?
    ): List<StudentEntity> {
        val merged = LinkedHashMap<String, StudentEntity>()
        parsedSchool?.students?.forEach { stu ->
            val key = StudentEntity.normalizeReferenceId(stu.studentUid).ifEmpty { "id:${stu.id}:${stu.displayFullName}" }
            merged[key] = stu
        }
        existingStudents.forEach { stu ->
            val key = StudentEntity.normalizeReferenceId(stu.studentUid).ifEmpty { "id:${stu.id}:${stu.displayFullName}" }
            merged.putIfAbsent(key, stu)
        }
        return merged.values.toList()
    }

    fun refreshAttributions(
        inspection: DualDbUploadInspection,
        existingStudents: List<StudentEntity>,
        preserveManualOverrides: Boolean = true
    ): DualDbUploadInspection {
        val pool = buildCandidatePool(existingStudents, inspection.parsedSchool)
        val manualOverrides = if (preserveManualOverrides) {
            inspection.vectorAttributions
                .filter { it.matchReason == VectorMatchReason.MANUAL && !it.targetStudentUid.isNullOrBlank() }
                .associate { it.vectorIndex to it.targetStudentUid!! }
        } else {
            emptyMap()
        }
        val attributions = autoAttributeVectors(
            vectors = inspection.parsedFaces?.vectors.orEmpty(),
            candidateStudents = pool,
            existingOverrides = manualOverrides
        )
        return inspection.copy(
            vectorAttributions = attributions,
            candidateStudents = pool
        )
    }

    fun exportToPublicEcoleFolder(
        context: Context,
        classes: List<SchoolClassEntity>,
        students: List<StudentEntity>,
        attendance: List<AttendanceEntity>,
        faceRecords: List<DecodedFaceVectorRecord>,
        skippedUnreadableFaces: Int
    ): DualDbExportResult {
        val workDir = File(context.cacheDir, "dual_db_export").apply { mkdirs() }
        val tempSchoolDb = File(workDir, DATABASE_FILE_NAME)
        val tempFacesDb = File(workDir, VISAGES_FILE_NAME)

        tempSchoolDb.delete()
        tempFacesDb.delete()

        try {
            val enrolledUids = faceRecords.map { it.studentUid }.toSet()
            writeSchoolDatabaseFile(
                targetFile = tempSchoolDb,
                classes = classes,
                students = students,
                attendance = attendance,
                enrolledUids = enrolledUids,
                faceVectorCount = faceRecords.size
            )
            writeFacesDatabaseFile(
                targetFile = tempFacesDb,
                faceRecords = faceRecords
            )

            val dbDisplay = publishFileToEcoleDownloads(context, tempSchoolDb, DATABASE_FILE_NAME)
            val visagesDisplay = publishFileToEcoleDownloads(context, tempFacesDb, VISAGES_FILE_NAME)

            return DualDbExportResult(
                folderDisplayPath = dbDisplay.substringBeforeLast('/', publicFolderDisplayPath()),
                databaseFileDisplay = dbDisplay,
                visagesFileDisplay = visagesDisplay,
                classesCount = classes.size,
                studentsCount = students.size,
                attendanceCount = attendance.size,
                faceVectorCount = faceRecords.size,
                skippedUnreadableFaces = skippedUnreadableFaces
            )
        } finally {
            tempSchoolDb.delete()
            tempFacesDb.delete()
        }
    }

    fun tryOpenPublicEcoleUris(context: Context): Pair<Uri?, Uri?> {
        var dbUri: Uri? = null
        var visagesUri: Uri? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            dbUri = findExistingMediaStoreDownloadUri(context, DATABASE_FILE_NAME)
            visagesUri = findExistingMediaStoreDownloadUri(context, VISAGES_FILE_NAME)
        }

        val legacyDir = legacyEcoleDownloadDir()
        if (dbUri == null) {
            val f = File(legacyDir, DATABASE_FILE_NAME)
            if (f.exists() && f.canRead() && f.length() > 0L) {
                dbUri = Uri.fromFile(f)
            }
        }
        if (visagesUri == null) {
            val f = File(legacyDir, VISAGES_FILE_NAME)
            if (f.exists() && f.canRead() && f.length() > 0L) {
                visagesUri = Uri.fromFile(f)
            }
        }

        if (dbUri == null && visagesUri == null) {
            val appFallbackDir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                SUBFOLDER_NAME
            )
            val fallbackDb = File(appFallbackDir, DATABASE_FILE_NAME)
            val fallbackVisages = File(appFallbackDir, VISAGES_FILE_NAME)
            if (fallbackDb.exists() && fallbackDb.canRead()) dbUri = Uri.fromFile(fallbackDb)
            if (fallbackVisages.exists() && fallbackVisages.canRead()) visagesUri = Uri.fromFile(fallbackVisages)
        }

        return dbUri to visagesUri
    }

    fun readAndParseDatabasesFromUris(
        context: Context,
        schoolDbUri: Uri?,
        facesDbUri: Uri?
    ): Pair<ParsedSchoolDb?, ParsedFacesDb?> {
        val uris = listOfNotNull(schoolDbUri, facesDbUri)
        if (uris.isEmpty()) return null to null
        val inspected = inspectUrisIntoUploadState(
            context = context,
            existing = DualDbUploadInspection(),
            newUris = uris
        )
        return inspected.parsedSchool to inspected.parsedFaces
    }

    fun classifyAndParseUris(
        context: Context,
        uris: List<Uri>
    ): Pair<ParsedSchoolDb?, ParsedFacesDb?> {
        val inspected = inspectUrisIntoUploadState(
            context = context,
            existing = DualDbUploadInspection(),
            newUris = uris
        )
        return inspected.parsedSchool to inspected.parsedFaces
    }

    fun parseVectorUrisOnly(
        context: Context,
        uris: List<Uri>
    ): ParsedFacesDb? {
        if (uris.isEmpty()) return null
        val inspected = inspectUrisIntoUploadState(
            context = context,
            existing = DualDbUploadInspection(),
            newUris = uris
        )
        return inspected.parsedFaces
    }

    fun inspectPublicEcoleFolder(
        context: Context,
        existingStudents: List<StudentEntity> = emptyList()
    ): DualDbUploadInspection {
        val (schoolUri, facesUri) = tryOpenPublicEcoleUris(context)
        val uris = listOfNotNull(schoolUri, facesUri)
        if (uris.isEmpty()) {
            return DualDbUploadInspection(candidateStudents = existingStudents)
        }
        return inspectUrisIntoUploadState(
            context = context,
            existing = DualDbUploadInspection(candidateStudents = existingStudents),
            newUris = uris,
            existingStudents = existingStudents
        )
    }

    fun inspectUrisIntoUploadState(
        context: Context,
        existing: DualDbUploadInspection,
        newUris: List<Uri>,
        existingStudents: List<StudentEntity> = existing.candidateStudents
    ): DualDbUploadInspection {
        if (newUris.isEmpty()) return existing
        val workDir = File(context.cacheDir, "dual_db_import").apply { mkdirs() }
        var state = existing.copy(
            unrecognizedFilesCount = 0,
            diagnostics = emptyList(),
            pendingEncryptedArchiveRaw = null,
            pendingEncryptedFileName = null
        )
        var unrecognized = 0
        val diagnostics = ArrayList<String>()

        newUris.forEachIndexed { idx, uri ->
            val temp = File(workDir, "picked_${System.currentTimeMillis()}_$idx.tmp")
            temp.delete()
            try {
                val displayName = resolveDisplayName(context, uri)
                if (!copyUriToFile(context, uri, temp)) {
                    unrecognized++
                    diagnostics.add("$displayName: lecture impossible")
                    return@forEachIndexed
                }

                val head = readFileHeader(temp, 64)
                val headLatin = String(head, Charsets.ISO_8859_1)

                when {
                    isSqliteFile(head) -> {
                        val asFaces = readFacesDatabaseFile(temp)
                        val asSchool = readSchoolDatabaseFile(temp)
                        if (asFaces == null && asSchool == null) {
                            unrecognized++
                            diagnostics.add("$displayName: aucune table students/face_vectors trouvée")
                        } else {
                            if (asFaces != null) {
                                val mergedVectors = mergeVectorLists(state.parsedFaces, asFaces)
                                state = state.copy(
                                    facesDbUri = uri,
                                    facesFileName = displayName,
                                    parsedFaces = mergedVectors
                                )
                            }
                            if (asSchool != null) {
                                state = state.copy(
                                    schoolDbUri = uri,
                                    schoolFileName = displayName,
                                    parsedSchool = asSchool
                                )
                            }
                        }
                    }

                    headLatin.startsWith("%PDF-") -> {
                        val parsedPdf = runCatching {
                            PdfRosterParser.parsePdfBytes(temp.readBytes())
                        }.getOrNull()
                        if (parsedPdf != null) {
                            state = state.copy(
                                schoolDbUri = uri,
                                schoolFileName = displayName,
                                parsedSchool = parsedPdf
                            )
                        } else {
                            unrecognized++
                            diagnostics.add("$displayName: tableau PDF illisible ou sans identifiants élèves")
                        }
                    }

                    else -> {
                        val text = runCatching { readUtfTextWithBom(temp) }.getOrNull().orEmpty()
                        val trimmed = text.removePrefix("\uFEFF").trim()
                        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)

                        when {
                            trimmed.startsWith("{") && trimmed.contains(EncryptedBackupEnvelope.ARCHIVE_FORMAT) -> {
                                state = state.copy(
                                    pendingEncryptedArchiveRaw = trimmed,
                                    pendingEncryptedFileName = displayName
                                )
                            }

                            trimmed.startsWith("{") || trimmed.startsWith("[") || ext == "json" -> {
                                val parsedJsonVectors = VectorBundleStorage.parseVectorJson(trimmed)
                                if (parsedJsonVectors != null) {
                                    val merged = mergeVectorLists(state.parsedFaces, parsedJsonVectors)
                                    state = state.copy(
                                        facesDbUri = uri,
                                        facesFileName = displayName,
                                        parsedFaces = merged
                                    )
                                } else {
                                    unrecognized++
                                    diagnostics.add("$displayName: JSON de vecteurs invalide")
                                }
                            }

                            else -> {
                                val parsedCsv = PdfRosterParser.parseCsvRoster(text)
                                if (parsedCsv != null) {
                                    state = state.copy(
                                        schoolDbUri = uri,
                                        schoolFileName = displayName,
                                        parsedSchool = parsedCsv
                                    )
                                } else {
                                    unrecognized++
                                    diagnostics.add("$displayName: format non reconnu (.db, .pdf, .csv, .json, .ehbackup)")
                                }
                            }
                        }
                    }
                }
            } finally {
                temp.delete()
            }
        }

        val withMeta = state.copy(
            unrecognizedFilesCount = unrecognized,
            diagnostics = diagnostics
        )
        return refreshAttributions(withMeta, existingStudents)
    }

    private fun mergeVectorLists(existing: ParsedFacesDb?, incoming: ParsedFacesDb): ParsedFacesDb {
        if (existing == null) return incoming
        val combined = LinkedHashMap<String, DecodedFaceVectorRecord>()
        existing.vectors.forEachIndexed { i, rec ->
            val key = rec.referenceId.ifEmpty { "idx:$i:${rec.fullName}" }
            combined[key] = rec
        }
        incoming.vectors.forEachIndexed { i, rec ->
            val key = rec.referenceId.ifEmpty { "new:$i:${rec.fullName}" }
            combined[key] = rec
        }
        return ParsedFacesDb(
            vectors = combined.values.toList(),
            skippedIncompatibleCount = existing.skippedIncompatibleCount + incoming.skippedIncompatibleCount
        )
    }

    private fun readUtfTextWithBom(file: File): String {
        val bytes = file.readBytes()
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun readFileHeader(file: File, maxBytes: Int): ByteArray {
        val len = minOf(maxBytes.toLong(), file.length()).toInt().coerceAtLeast(0)
        if (len == 0) return ByteArray(0)
        return file.inputStream().use { input ->
            val buf = ByteArray(len)
            val read = input.read(buf)
            if (read <= 0) ByteArray(0) else if (read == len) buf else buf.copyOf(read)
        }
    }

    private fun isSqliteFile(header: ByteArray): Boolean {
        if (header.size < SQLITE_MAGIC.size) return false
        for (i in SQLITE_MAGIC.indices) {
            if (header[i] != SQLITE_MAGIC[i]) return false
        }
        return true
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.lastPathSegment ?: "database.db"
        }
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "database.db"
    }

    private fun writeSchoolDatabaseFile(
        targetFile: File,
        classes: List<SchoolClassEntity>,
        students: List<StudentEntity>,
        attendance: List<AttendanceEntity>,
        enrolledUids: Set<String>,
        faceVectorCount: Int
    ) {
        val db = SQLiteDatabase.openOrCreateDatabase(targetFile, null)
        try {
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            db.beginTransaction()
            try {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS export_metadata (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS school_classes (
                        id INTEGER PRIMARY KEY,
                        name TEXT NOT NULL,
                        level TEXT NOT NULL,
                        teacher_name TEXT NOT NULL,
                        color_hex INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS students (
                        id INTEGER PRIMARY KEY,
                        student_uid TEXT NOT NULL UNIQUE,
                        reference_id TEXT NOT NULL DEFAULT '',
                        first_name TEXT NOT NULL DEFAULT '',
                        last_name TEXT NOT NULL DEFAULT '',
                        full_name TEXT NOT NULL,
                        class_name TEXT NOT NULL,
                        gender TEXT NOT NULL,
                        is_active INTEGER NOT NULL,
                        avatar_color_hex INTEGER NOT NULL,
                        badge_code TEXT NOT NULL,
                        biometric_consent INTEGER NOT NULL,
                        has_enrolled_face INTEGER NOT NULL,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS attendance_records (
                        id INTEGER PRIMARY KEY,
                        student_id INTEGER NOT NULL,
                        student_uid TEXT,
                        reference_id TEXT,
                        student_name TEXT NOT NULL,
                        class_name TEXT NOT NULL,
                        gender TEXT NOT NULL,
                        date_key TEXT NOT NULL,
                        timestamp_millis INTEGER NOT NULL,
                        time_formatted TEXT NOT NULL,
                        method TEXT NOT NULL,
                        status TEXT NOT NULL
                    )
                    """.trimIndent()
                )

                val now = System.currentTimeMillis()
                val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(now))
                val meta = listOf(
                    "schema_version" to EXPORT_SCHEMA_VERSION,
                    "app_name" to "École",
                    "exported_at_millis" to now.toString(),
                    "exported_at_iso" to iso,
                    "classes_count" to classes.size.toString(),
                    "students_count" to students.size.toString(),
                    "attendance_count" to attendance.size.toString(),
                    "enrolled_faces_count" to faceVectorCount.toString(),
                    "companion_faces_db" to VISAGES_FILE_NAME
                )
                for ((k, v) in meta) {
                    db.insert(
                        "export_metadata",
                        null,
                        ContentValues().apply {
                            put("key", k)
                            put("value", v)
                        }
                    )
                }

                for (cls in classes) {
                    db.insert(
                        "school_classes",
                        null,
                        ContentValues().apply {
                            put("id", cls.id)
                            put("name", cls.name)
                            put("level", cls.level)
                            put("teacher_name", cls.teacherName)
                            put("color_hex", cls.colorHex)
                        }
                    )
                }

                val uidByStudentId = HashMap<Int, String>(students.size)
                for (stu in students) {
                    uidByStudentId[stu.id] = stu.referenceId
                    val hasFace = stu.studentUid in enrolledUids || stu.hasEnrolledFace
                    db.insert(
                        "students",
                        null,
                        ContentValues().apply {
                            put("id", stu.id)
                            put("student_uid", stu.referenceId)
                            put("reference_id", stu.referenceId)
                            put("first_name", stu.resolvedFirstName)
                            put("last_name", stu.resolvedLastName)
                            put("full_name", stu.displayFullName)
                            put("class_name", stu.className)
                            put("gender", stu.gender)
                            put("is_active", if (stu.isActive) 1 else 0)
                            put("avatar_color_hex", stu.avatarColorHex)
                            put("badge_code", stu.badgeCode)
                            put("biometric_consent", if (stu.biometricConsent) 1 else 0)
                            put("has_enrolled_face", if (hasFace) 1 else 0)
                            put("created_at", stu.createdAt)
                        }
                    )
                }

                for (att in attendance) {
                    val refUid = uidByStudentId[att.studentId]
                    db.insert(
                        "attendance_records",
                        null,
                        ContentValues().apply {
                            put("id", att.id)
                            put("student_id", att.studentId)
                            put("student_uid", refUid)
                            put("reference_id", refUid)
                            put("student_name", att.studentName)
                            put("class_name", att.className)
                            put("gender", att.gender)
                            put("date_key", att.dateKey)
                            put("timestamp_millis", att.timestampMillis)
                            put("time_formatted", att.timeFormatted)
                            put("method", att.method)
                            put("status", att.status)
                        }
                    )
                }

                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun writeFacesDatabaseFile(
        targetFile: File,
        faceRecords: List<DecodedFaceVectorRecord>
    ) {
        val db = SQLiteDatabase.openOrCreateDatabase(targetFile, null)
        try {
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            db.beginTransaction()
            try {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS visages_metadata (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS face_vectors (
                        student_uid TEXT PRIMARY KEY,
                        reference_id TEXT NOT NULL DEFAULT '',
                        student_id INTEGER NOT NULL,
                        first_name TEXT NOT NULL DEFAULT '',
                        last_name TEXT NOT NULL DEFAULT '',
                        full_name TEXT NOT NULL,
                        class_name TEXT NOT NULL,
                        badge_code TEXT NOT NULL,
                        biometric_consent INTEGER NOT NULL,
                        model_version TEXT NOT NULL,
                        embedding_dimension INTEGER NOT NULL,
                        vector_json TEXT NOT NULL,
                        vector_blob BLOB NOT NULL,
                        face_enrolled_at INTEGER
                    )
                    """.trimIndent()
                )

                val now = System.currentTimeMillis()
                val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(now))
                val meta = listOf(
                    "schema_version" to EXPORT_SCHEMA_VERSION,
                    "model_version" to FaceRecognitionEngine.MODEL_VERSION,
                    "embedding_dimension" to FaceRecognitionEngine.EMBEDDING_DIMENSION.toString(),
                    "face_vector_count" to faceRecords.size.toString(),
                    "exported_at_millis" to now.toString(),
                    "exported_at_iso" to iso,
                    "companion_school_db" to DATABASE_FILE_NAME
                )
                for ((k, v) in meta) {
                    db.insert(
                        "visages_metadata",
                        null,
                        ContentValues().apply {
                            put("key", k)
                            put("value", v)
                        }
                    )
                }

                for (record in faceRecords) {
                    val split = StudentEntity.splitFullName(record.fullName)
                    val first = record.firstName.trim().ifEmpty { split.first }
                    val last = record.lastName.trim().ifEmpty { split.second }
                    val composedFull = StudentEntity.composeFullName(first, last, record.fullName)
                    val refId = StudentEntity.normalizeReferenceId(record.studentUid)
                    db.insert(
                        "face_vectors",
                        null,
                        ContentValues().apply {
                            put("student_uid", refId)
                            put("reference_id", refId)
                            put("student_id", record.studentId)
                            put("first_name", first)
                            put("last_name", last)
                            put("full_name", composedFull)
                            put("class_name", record.className)
                            put("badge_code", record.badgeCode)
                            put("biometric_consent", if (record.biometricConsent) 1 else 0)
                            put("model_version", record.modelVersion)
                            put("embedding_dimension", record.embeddingDimension)
                            put("vector_json", encodeFloatArrayToJson(record.vector))
                            put("vector_blob", encodeFloatArrayToBlob(record.vector))
                            if (record.faceEnrolledAt != null) {
                                put("face_enrolled_at", record.faceEnrolledAt)
                            } else {
                                putNull("face_enrolled_at")
                            }
                        }
                    )
                }

                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun readSchoolDatabaseFile(file: File): ParsedSchoolDb? {
        if (!file.exists() || file.length() == 0L) return null
        val db = runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        }.getOrNull() ?: return null

        return try {
            val tableNames = queryTableNames(db)
            val studentTable = listOf("students", "eleves", "students_table").firstOrNull { it in tableNames }
                ?: return null

            val classes = mutableListOf<SchoolClassEntity>()
            val classTable = listOf("school_classes", "classes").firstOrNull { it in tableNames }
            if (classTable != null) {
                val clsCols = queryColumnNames(db, classTable)
                db.rawQuery("SELECT * FROM $classTable", null).use { cursor ->
                    var autoIdx = 1
                    while (cursor.moveToNext()) {
                        val name = cursor.getOptString(clsCols, "name", "class_name", "nom").orEmpty().trim()
                        if (name.isEmpty()) continue
                        val level = cursor.getOptString(clsCols, "level", "niveau")
                            ?.trim().orEmpty()
                            .ifEmpty { name.substringBefore(" ").ifBlank { "1AM" } }
                        val teacher = cursor.getOptString(clsCols, "teacherName", "teacher_name", "enseignant").orEmpty()
                        val color = cursor.getOptLong(clsCols, "colorHex", "color_hex")
                            ?: CLASS_PALETTE[(autoIdx - 1) % CLASS_PALETTE.size]
                        val id = cursor.getOptInt(clsCols, "id") ?: autoIdx
                        classes.add(
                            SchoolClassEntity(
                                id = id,
                                name = name,
                                level = level,
                                teacherName = teacher,
                                colorHex = color
                            )
                        )
                        autoIdx++
                    }
                }
            }

            val students = mutableListOf<StudentEntity>()
            val stuCols = queryColumnNames(db, studentTable)
            val classesByName = classes.associateBy { it.name }.toMutableMap()

            db.rawQuery("SELECT * FROM $studentTable", null).use { cursor ->
                var autoStuId = 1
                while (cursor.moveToNext()) {
                    val firstCol = cursor.getOptString(stuCols, "firstName", "first_name", "prenom", "الاسم").orEmpty().trim()
                    val lastCol = cursor.getOptString(stuCols, "lastName", "last_name", "nom", "اللقب").orEmpty().trim()
                    val fullCol = cursor.getOptString(stuCols, "fullName", "full_name", "nom_complet", "name").orEmpty().trim()
                    val split = StudentEntity.splitFullName(fullCol)
                    val firstName = firstCol.ifEmpty { split.first }
                    val lastName = lastCol.ifEmpty { split.second }
                    val composedName = StudentEntity.composeFullName(firstName, lastName, fullCol)

                    val rawUid = cursor.getOptString(
                        stuCols,
                        "reference_id",
                        "referenceId",
                        "studentUid",
                        "student_uid",
                        "id_eleve",
                        "matricule",
                        "uid"
                    ).orEmpty()
                    val rawBadge = cursor.getOptString(stuCols, "badgeCode", "badge_code", "badge", "qr_code").orEmpty()
                    val refUid = StudentEntity.normalizeReferenceId(rawUid).ifBlank {
                        rawBadge.trim().ifBlank { "REF-$autoStuId" }
                    }
                    if (composedName.isBlank() && rawUid.isBlank()) continue

                    val stuId = cursor.getOptInt(stuCols, "id") ?: autoStuId
                    val className = cursor.getOptString(stuCols, "className", "class_name", "classe", "class")
                        ?.trim().orEmpty().ifBlank { "1AM 1" }
                    if (className !in classesByName) {
                        val autoClass = SchoolClassEntity(
                            id = classesByName.size + 1,
                            name = className,
                            level = className.substringBefore(" ").ifBlank { "1AM" },
                            teacherName = "",
                            colorHex = CLASS_PALETTE[classesByName.size % CLASS_PALETTE.size]
                        )
                        classesByName[className] = autoClass
                        classes.add(autoClass)
                    }

                    val genderRaw = cursor.getOptString(stuCols, "gender", "sexe", "genre").orEmpty().trim()
                    val gender = if (genderRaw.equals("M", true) || genderRaw.contains("ذكر") || genderRaw.contains("boy", true) || genderRaw.contains("gar", true)) {
                        "M"
                    } else {
                        "F"
                    }

                    val isActive = (cursor.getOptInt(stuCols, "isActive", "is_active", "active") ?: 1) != 0
                    val avatarColor = cursor.getOptLong(stuCols, "avatarColorHex", "avatar_color_hex")
                        ?: AVATAR_PALETTE[(autoStuId - 1) % AVATAR_PALETTE.size]
                    val badgeCode = rawBadge.trim().ifBlank { refUid }
                    val consent = (cursor.getOptInt(stuCols, "biometricConsent", "biometric_consent", "consent") ?: 1) != 0
                    val createdAt = cursor.getOptLong(stuCols, "createdAt", "created_at") ?: System.currentTimeMillis()
                    val encVec = cursor.getOptString(stuCols, "encryptedFaceEmbedding", "encrypted_face_embedding")
                    val modelVer = cursor.getOptString(stuCols, "embeddingModelVersion", "embedding_model_version")
                    val dim = cursor.getOptInt(stuCols, "embeddingDimension", "embedding_dimension") ?: 0
                    val enrolledAt = cursor.getOptLong(stuCols, "faceEnrolledAt", "face_enrolled_at")

                    students.add(
                        StudentEntity(
                            id = stuId,
                            studentUid = refUid,
                            firstName = firstName,
                            lastName = lastName,
                            fullName = composedName.ifBlank { refUid },
                            className = className,
                            gender = gender,
                            isActive = isActive,
                            avatarColorHex = avatarColor,
                            badgeCode = badgeCode,
                            biometricConsent = consent,
                            createdAt = createdAt,
                            encryptedFaceEmbedding = encVec,
                            embeddingModelVersion = modelVer,
                            embeddingDimension = dim,
                            faceEnrolledAt = enrolledAt
                        )
                    )
                    autoStuId++
                }
            }

            val attendance = mutableListOf<AttendanceEntity>()
            if ("attendance_records" in tableNames) {
                val attCols = queryColumnNames(db, "attendance_records")
                db.rawQuery("SELECT * FROM attendance_records", null).use { cursor ->
                    var autoAttId = 1
                    while (cursor.moveToNext()) {
                        val stuName = cursor.getOptString(attCols, "studentName", "student_name").orEmpty().trim()
                        if (stuName.isEmpty()) continue
                        attendance.add(
                            AttendanceEntity(
                                id = cursor.getOptInt(attCols, "id") ?: autoAttId,
                                studentId = cursor.getOptInt(attCols, "studentId", "student_id") ?: 0,
                                studentName = stuName,
                                className = cursor.getOptString(attCols, "className", "class_name").orEmpty(),
                                gender = cursor.getOptString(attCols, "gender").orEmpty().ifBlank { "F" },
                                dateKey = cursor.getOptString(attCols, "dateKey", "date_key").orEmpty(),
                                timestampMillis = cursor.getOptLong(attCols, "timestampMillis", "timestamp_millis") ?: 0L,
                                timeFormatted = cursor.getOptString(attCols, "timeFormatted", "time_formatted").orEmpty(),
                                method = cursor.getOptString(attCols, "method").orEmpty().ifBlank { "FACIAL" },
                                status = cursor.getOptString(attCols, "status").orEmpty().ifBlank { "PRESENT" }
                            )
                        )
                        autoAttId++
                    }
                }
            }

            ParsedSchoolDb(classes = classes, students = students, attendance = attendance)
        } catch (_: Throwable) {
            null
        } finally {
            db.close()
        }
    }

    private fun readFacesDatabaseFile(file: File): ParsedFacesDb? {
        if (!file.exists() || file.length() == 0L) return null
        val db = runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        }.getOrNull() ?: return null

        return try {
            val tableNames = queryTableNames(db)
            val faceTable = listOf("face_vectors", "visages", "vectors").firstOrNull { it in tableNames }
                ?: return null

            val faceCols = queryColumnNames(db, faceTable)
            val vectors = mutableListOf<DecodedFaceVectorRecord>()
            var skippedIncompatible = 0

            db.rawQuery("SELECT * FROM $faceTable", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val rawUid = cursor.getOptString(
                        faceCols,
                        "reference_id",
                        "referenceId",
                        "student_uid",
                        "studentUid",
                        "id_eleve",
                        "matricule"
                    ).orEmpty()
                    val uid = StudentEntity.normalizeReferenceId(rawUid)
                    val studentId = cursor.getOptInt(faceCols, "student_id", "studentId") ?: 0
                    val rawFullName = cursor.getOptString(faceCols, "full_name", "fullName", "name").orEmpty()
                    val split = StudentEntity.splitFullName(rawFullName)
                    val firstName = cursor.getOptString(faceCols, "first_name", "firstName").orEmpty().trim().ifEmpty { split.first }
                    val lastName = cursor.getOptString(faceCols, "last_name", "lastName").orEmpty().trim().ifEmpty { split.second }
                    val className = cursor.getOptString(faceCols, "class_name", "className").orEmpty()
                    val badgeCode = cursor.getOptString(faceCols, "badge_code", "badgeCode").orEmpty()
                    val consent = (cursor.getOptInt(faceCols, "biometric_consent", "biometricConsent") ?: 1) != 0
                    val modelVersion = cursor.getOptString(faceCols, "model_version", "modelVersion").orEmpty()
                    val vectorJson = cursor.getOptString(faceCols, "vector_json", "vectorJson", "vector")
                    val vectorBlob = cursor.getOptBlob(faceCols, "vector_blob", "vectorBlob", "embedding")
                    val enrolledAt = cursor.getOptLong(faceCols, "face_enrolled_at", "faceEnrolledAt")

                    val floats = vectorBlob?.let { decodeBlobToFloatArray(it) }
                        ?: vectorJson?.let { decodeJsonToFloatArray(it) }

                    val modelCompatible = modelVersion.isBlank() || modelVersion == FaceRecognitionEngine.MODEL_VERSION
                    if (floats == null ||
                        !modelCompatible ||
                        floats.size != FaceRecognitionEngine.EMBEDDING_DIMENSION
                    ) {
                        skippedIncompatible++
                        continue
                    }

                    vectors.add(
                        DecodedFaceVectorRecord(
                            studentUid = uid,
                            studentId = studentId,
                            firstName = firstName,
                            lastName = lastName,
                            fullName = StudentEntity.composeFullName(firstName, lastName, rawFullName),
                            className = className,
                            badgeCode = badgeCode.ifBlank { uid },
                            biometricConsent = consent,
                            modelVersion = FaceRecognitionEngine.MODEL_VERSION,
                            embeddingDimension = floats.size,
                            vector = floats,
                            faceEnrolledAt = enrolledAt
                        )
                    )
                }
            }

            ParsedFacesDb(vectors = vectors, skippedIncompatibleCount = skippedIncompatible)
        } catch (_: Throwable) {
            null
        } finally {
            db.close()
        }
    }

    private fun queryTableNames(db: SQLiteDatabase): Set<String> {
        val names = HashSet<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { names.add(it) }
            }
        }
        return names
    }

    private fun queryColumnNames(db: SQLiteDatabase, table: String): Set<String> {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(1)?.let { cols.add(it) }
            }
        }
        return cols
    }

    private fun Cursor.findCol(availableCols: Set<String>, vararg candidates: String): Int {
        for (c in candidates) {
            if (c in availableCols) {
                val idx = getColumnIndex(c)
                if (idx >= 0) return idx
            }
        }
        return -1
    }

    private fun Cursor.getOptString(cols: Set<String>, vararg names: String): String? {
        val idx = findCol(cols, *names)
        if (idx < 0 || isNull(idx)) return null
        return runCatching { getString(idx) }.getOrNull()
    }

    private fun Cursor.getOptInt(cols: Set<String>, vararg names: String): Int? {
        val idx = findCol(cols, *names)
        if (idx < 0 || isNull(idx)) return null
        return runCatching { getInt(idx) }.getOrNull()
    }

    private fun Cursor.getOptLong(cols: Set<String>, vararg names: String): Long? {
        val idx = findCol(cols, *names)
        if (idx < 0 || isNull(idx)) return null
        return runCatching { getLong(idx) }.getOrNull()
    }

    private fun Cursor.getOptBlob(cols: Set<String>, vararg names: String): ByteArray? {
        val idx = findCol(cols, *names)
        if (idx < 0 || isNull(idx)) return null
        return runCatching { getBlob(idx) }.getOrNull()
    }

    private fun publishFileToEcoleDownloads(
        context: Context,
        sourceFile: File,
        displayName: String
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativeDir = "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME"
            findExistingMediaStoreDownloadUri(context, displayName)?.let { oldUri ->
                runCatching { resolver.delete(oldUri, null, null) }
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, SQLITE_MIME_TYPE)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val itemUri = resolver.insert(collection, values)
            if (itemUri != null) {
                try {
                    resolver.openOutputStream(itemUri, "wt")?.use { out ->
                        sourceFile.inputStream().use { input ->
                            input.copyTo(out)
                        }
                    } ?: error("Cannot open MediaStore stream for $displayName")

                    val readyValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    resolver.update(itemUri, readyValues, null, null)
                    return "$relativeDir/$displayName"
                } catch (e: Throwable) {
                    runCatching { resolver.delete(itemUri, null, null) }
                    throw e
                }
            }
        }

        // API 24-28 fallback (no broad storage permission requested)
        val publicDir = legacyEcoleDownloadDir()
        val copiedToPublic = runCatching {
            if (!publicDir.exists()) publicDir.mkdirs()
            val dst = File(publicDir, displayName)
            sourceFile.copyTo(dst, overwrite = true)
            dst.absolutePath
        }.getOrNull()
        if (copiedToPublic != null) return copiedToPublic

        val appDownloadsDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            SUBFOLDER_NAME
        ).apply { mkdirs() }
        val appTarget = File(appDownloadsDir, displayName)
        sourceFile.copyTo(appTarget, overwrite = true)
        return appTarget.absolutePath
    }

    private fun findExistingMediaStoreDownloadUri(context: Context, displayName: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH
        )
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf(displayName, "%$SUBFOLDER_NAME%")
        return runCatching {
            context.contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    ContentUris.withAppendedId(collection, id)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun legacyEcoleDownloadDir(): File =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SUBFOLDER_NAME
        )

    private fun copyUriToFile(context: Context, uri: Uri, dest: File): Boolean =
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out ->
                    input.copyTo(out)
                }
                dest.exists() && dest.length() > 0L
            } ?: false
        }.getOrDefault(false)
}
