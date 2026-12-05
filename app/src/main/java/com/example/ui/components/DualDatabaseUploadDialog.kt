package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DbImportMode
import com.example.data.local.DualDbUploadInspection
import com.example.data.local.VectorAttributionItem
import com.example.data.local.VectorMatchReason
import com.example.data.local.entity.StudentEntity
import com.example.data.security.ArchiveInspectionResult
import com.example.ui.i18n.LocalHorizonStrings
import com.example.ui.theme.AcceptedGreenBgSoft
import com.example.ui.theme.AcceptedGreenDark
import com.example.ui.theme.ErrorRedMid
import com.example.ui.theme.PrimaryViolet
import com.example.ui.theme.ResponsiveModalDialog
import com.example.ui.theme.SoftLavender
import com.example.ui.theme.SubtleBorder
import com.example.ui.theme.WarningOrangeBgSoft
import com.example.ui.theme.WarningOrangeDark

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DualDatabaseUploadDialog(
    inspection: DualDbUploadInspection,
    onPickFiles: () -> Unit,
    onLoadFromEcoleFolder: () -> Unit,
    onChangeImportMode: (DbImportMode) -> Unit,
    onReassignVector: (Int, StudentEntity?) -> Unit,
    onInspectPendingArchive: (String, String) -> ArchiveInspectionResult,
    onApplyPendingArchive: (ArchiveInspectionResult.Valid) -> Unit,
    onClearPendingArchive: () -> Unit,
    onConfirmApply: () -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    var pickingForVectorIndex by remember { mutableStateOf<Int?>(null) }
    var showAllAttributions by remember { mutableStateOf(false) }

    var archivePassword by remember(inspection.pendingEncryptedFileName) { mutableStateOf("") }
    var archiveError by remember(inspection.pendingEncryptedFileName) { mutableStateOf<String?>(null) }

    ResponsiveModalDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.FileUpload, contentDescription = null, tint = PrimaryViolet)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.uploadDualDbTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = strings.closeDesc)
                }
            }

            Text(
                text = strings.uploadUnifiedSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Single unified file-picker button + compact /ecole/ scan action
            Button(
                onClick = onPickFiles,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("pick_database_files_button")
            ) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(strings.pickUnifiedFilesButton, fontWeight = FontWeight.Bold)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.supportedFormatsHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onLoadFromEcoleFolder,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("load_from_ecole_folder_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(strings.scanEcoleFolderShort, fontWeight = FontWeight.SemiBold)
                }
            }

            // Detected School Roster / Database Card
            if (inspection.hasSchoolDb) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AcceptedGreenBgSoft,
                    border = BorderStroke(1.dp, AcceptedGreenDark.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = AcceptedGreenDark,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = inspection.schoolFileName ?: "database.db",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = AcceptedGreenDark,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = String.format(
                                    strings.dualDbSchoolReadyFmt,
                                    inspection.schoolFileName ?: "database.db",
                                    inspection.classesCount,
                                    inspection.studentsCount,
                                    inspection.attendanceCount
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = AcceptedGreenDark
                            )
                            if (inspection.excludedNonHalfBoardCount > 0) {
                                Text(
                                    text = String.format(
                                        strings.excludedNonHalfBoardFmt,
                                        inspection.excludedNonHalfBoardCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AcceptedGreenDark
                                )
                            }
                        }
                    }
                }
            }

            // Detected Face Vectors Card
            if (inspection.hasFacesDb) {
                val hasUnmatched = inspection.unmatchedVectorsCount > 0
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (hasUnmatched) WarningOrangeBgSoft else AcceptedGreenBgSoft,
                    border = BorderStroke(
                        1.dp,
                        if (hasUnmatched) WarningOrangeDark.copy(alpha = 0.35f) else AcceptedGreenDark.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Face,
                                contentDescription = null,
                                tint = if (hasUnmatched) WarningOrangeDark else AcceptedGreenDark,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = inspection.facesFileName ?: "visages.db",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (hasUnmatched) WarningOrangeDark else AcceptedGreenDark,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = String.format(
                                        strings.vectorsAttributionSummaryFmt,
                                        inspection.faceVectorsCount,
                                        inspection.attributedVectorsCount,
                                        inspection.unmatchedVectorsCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (hasUnmatched) WarningOrangeDark else AcceptedGreenDark
                                )
                            }
                        }
                        if (inspection.skippedIncompatibleFacesCount > 0) {
                            Text(
                                text = String.format(
                                    strings.skippedVectorsWarningFmt,
                                    inspection.skippedIncompatibleFacesCount
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = WarningOrangeDark
                            )
                        }
                    }
                }
            }

            // Empty placeholder hint when nothing selected yet
            if (!inspection.hasAnyValidDb && !inspection.hasPendingEncryptedArchive) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SoftLavender.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, SubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = PrimaryViolet)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = strings.dualDbNoFileSelected,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Encrypted .ehbackup inline unlock if user selected an encrypted archive
            if (inspection.hasPendingEncryptedArchive) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SoftLavender.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, PrimaryViolet.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Lock, contentDescription = null, tint = PrimaryViolet)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${strings.decryptBackupTitle} • ${inspection.pendingEncryptedFileName ?: ""}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onClearPendingArchive,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = strings.closeDesc, modifier = Modifier.size(18.dp))
                            }
                        }
                        OutlinedTextField(
                            value = archivePassword,
                            onValueChange = {
                                archivePassword = it
                                archiveError = null
                            },
                            label = { Text(strings.archivePasswordLabel) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        archiveError?.let {
                            Text(it, color = ErrorRedMid, style = MaterialTheme.typography.labelSmall)
                        }
                        Button(
                            onClick = {
                                val raw = inspection.pendingEncryptedArchiveRaw ?: return@Button
                                when (val res = onInspectPendingArchive(raw, archivePassword)) {
                                    is ArchiveInspectionResult.Valid -> onApplyPendingArchive(res)
                                    ArchiveInspectionResult.CorruptedOrWrongPassword ->
                                        archiveError = strings.wrongPasswordOrAltered
                                    is ArchiveInspectionResult.IncompatibleModel ->
                                        archiveError = String.format(strings.incompatibleModelFmt, res.found, res.expected)
                                    is ArchiveInspectionResult.IncompatibleDimensions ->
                                        archiveError = String.format(strings.incompatibleDimensionFmt, res.found, res.expected)
                                    ArchiveInspectionResult.InvalidFormat ->
                                        archiveError = strings.invalidBackupFormat
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(strings.verifyArchiveButton, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Merge vs Replace Safety Mode Selector
            if (inspection.hasSchoolDb) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = strings.importModeTitle,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = inspection.importMode == DbImportMode.MERGE,
                            onClick = { onChangeImportMode(DbImportMode.MERGE) },
                            label = { Text(strings.importModeMergeLabel) },
                            modifier = Modifier.testTag("import_mode_merge_chip")
                        )
                        FilterChip(
                            selected = inspection.importMode == DbImportMode.REPLACE,
                            onClick = { onChangeImportMode(DbImportMode.REPLACE) },
                            label = { Text(strings.importModeReplaceLabel) },
                            modifier = Modifier.testTag("import_mode_replace_chip")
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (inspection.importMode == DbImportMode.MERGE) AcceptedGreenBgSoft else WarningOrangeBgSoft,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (inspection.importMode == DbImportMode.MERGE) Icons.Rounded.Shield else Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = if (inspection.importMode == DbImportMode.MERGE) AcceptedGreenDark else WarningOrangeDark,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (inspection.importMode == DbImportMode.MERGE) {
                                    strings.importModeMergeHint
                                } else {
                                    strings.importModeReplaceHint
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (inspection.importMode == DbImportMode.MERGE) AcceptedGreenDark else WarningOrangeDark
                            )
                        }
                    }
                }
            }

            // Per-Vector Attribution Section (Reference ID binding & manual assignment)
            if (inspection.vectorAttributions.isNotEmpty()) {
                HorizontalDivider(color = SubtleBorder)
                Text(
                    text = strings.vectorAttributionSectionTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryViolet
                )
                val sorted = remember(inspection.vectorAttributions) {
                    inspection.vectorAttributions.sortedBy { it.isAttributed }
                }
                val visibleItems = if (showAllAttributions) sorted else sorted.take(6)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    visibleItems.forEach { item ->
                        VectorAttributionRow(
                            item = item,
                            onAssignClick = { pickingForVectorIndex = item.vectorIndex }
                        )
                    }
                }

                if (sorted.size > 6) {
                    TextButton(
                        onClick = { showAllAttributions = !showAllAttributions },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (showAllAttributions) {
                                strings.showFewerVectorsLabel
                            } else {
                                String.format(strings.showAllVectorsFmt, sorted.size)
                            }
                        )
                    }
                }
            }

            // Diagnostics / Unrecognized warnings
            if (inspection.diagnostics.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = WarningOrangeBgSoft,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        inspection.diagnostics.forEach { line ->
                            Text(
                                text = "• $line",
                                color = ErrorRedMid,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Text(strings.cancelButton)
                }
                Button(
                    onClick = onConfirmApply,
                    enabled = inspection.hasAnyValidDb,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1.2f)
                        .heightIn(min = 48.dp)
                        .testTag("confirm_upload_db_button")
                ) {
                    Text(strings.confirmLoadDatabaseButton, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    pickingForVectorIndex?.let { vecIdx ->
        StudentReferencePickerDialog(
            candidates = inspection.candidateStudents,
            onSelectStudent = { selected ->
                onReassignVector(vecIdx, selected)
                pickingForVectorIndex = null
            },
            onDismiss = { pickingForVectorIndex = null }
        )
    }
}

@Composable
private fun VectorAttributionRow(
    item: VectorAttributionItem,
    onAssignClick: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    val refDisplay = item.record.referenceId.ifBlank { "—" }
    val sourceLabel = item.record.fullName.ifBlank { refDisplay }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (item.isAttributed) SoftLavender.copy(alpha = 0.55f) else WarningOrangeBgSoft.copy(alpha = 0.7f),
        border = BorderStroke(
            1.dp,
            if (item.isAttributed) SubtleBorder else WarningOrangeDark.copy(alpha = 0.35f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = sourceLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "ID: $refDisplay",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val targetDesc = if (item.isAttributed) {
                    val reasonTag = when (item.matchReason) {
                        VectorMatchReason.EXACT_REFERENCE_ID -> strings.matchReasonExactId
                        VectorMatchReason.BADGE_CODE -> strings.matchReasonBadge
                        VectorMatchReason.NAME_MATCH -> strings.matchReasonName
                        VectorMatchReason.MANUAL -> strings.matchReasonManual
                        VectorMatchReason.UNMATCHED -> strings.matchReasonUnmatched
                    }
                    "→ ${item.targetStudentName} (${item.targetStudentClass ?: ""}) • $reasonTag"
                } else {
                    strings.matchReasonUnmatched
                }
                Text(
                    text = targetDesc,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (item.isAttributed) AcceptedGreenDark else WarningOrangeDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onAssignClick,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("assign_vector_button_${item.vectorIndex}")
            ) {
                Icon(Icons.Outlined.PersonSearch, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(strings.assignVectorButton, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun StudentReferencePickerDialog(
    candidates: List<StudentEntity>,
    onSelectStudent: (StudentEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(candidates, query) {
        val q = query.trim()
        val list = if (q.isEmpty()) {
            candidates
        } else {
            candidates.filter {
                it.referenceId.contains(q, ignoreCase = true) ||
                    it.displayFullName.contains(q, ignoreCase = true) ||
                    it.className.contains(q, ignoreCase = true) ||
                    it.badgeCode.contains(q, ignoreCase = true)
            }
        }
        list.take(30)
    }

    ResponsiveModalDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.assignVectorPickerTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = strings.closeDesc)
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(strings.assignVectorSearchPlaceholder) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("assign_vector_search_input")
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (filtered.isEmpty()) {
                    Text(
                        text = strings.noStudentsFound,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    filtered.forEach { stu ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SoftLavender.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, SubtleBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectStudent(stu) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stu.displayFullName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "ID: ${stu.referenceId} • ${stu.className}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (stu.hasEnrolledFace) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = AcceptedGreenDark,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
