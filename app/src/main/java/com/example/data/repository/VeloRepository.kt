package com.example.data.repository

import com.example.data.local.BrowserProfileDao
import com.example.data.local.CsvDatasetDao
import com.example.data.local.CsvRowDao
import com.example.data.local.ReportDao
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class VeloRepository(
    private val profileDao: BrowserProfileDao,
    private val csvDatasetDao: CsvDatasetDao,
    private val csvRowDao: CsvRowDao,
    private val reportDao: ReportDao
) {
    val profilesFlow: Flow<List<BrowserProfile>> = profileDao.observeAll()
    val csvDatasetsFlow: Flow<List<CsvDatasetEntity>> = csvDatasetDao.observeAll()
    val csvRowsFlow: Flow<List<CsvRowEntity>> = csvRowDao.observeAll()
    val recentReportsFlow: Flow<List<ApiReportEntity>> = reportDao.observeRecentReports()
    val recentActivityLogsFlow: Flow<List<ActivityLogEntity>> = reportDao.observeRecentActivityLogs()

    fun observeProfile(id: Long): Flow<BrowserProfile?> = profileDao.observeById(id)

    suspend fun createProfile(
        name: String,
        userAgentMode: String,
        customUserAgent: String,
        colorHex: Long
    ): Long {
        val key = "prof_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        return profileDao.insert(
            BrowserProfile(
                name = name.trim(),
                webkitProfileKey = key,
                userAgentMode = userAgentMode,
                customUserAgent = customUserAgent.trim(),
                colorHex = colorHex
            )
        )
    }

    suspend fun updateProfile(profile: BrowserProfile) = profileDao.update(profile)

    suspend fun deleteProfile(profile: BrowserProfile) = profileDao.delete(profile)

    suspend fun setProfileEnabled(id: Long, enabled: Boolean) =
        profileDao.setEnabledForBurst(id, enabled)

    suspend fun setProfileCsvDataset(profileId: Long, datasetId: Long, rowIndex: Int = 0) =
        profileDao.updateSelectedCsv(profileId, datasetId, rowIndex.coerceAtLeast(0))

    suspend fun setProfileCsvRowIndex(profileId: Long, rowIndex: Int) =
        profileDao.updateSelectedCsvRowIndex(profileId, rowIndex.coerceAtLeast(0))

    suspend fun getEnabledProfiles(): List<BrowserProfile> = profileDao.getEnabledOnce()

    suspend fun getAllProfilesOnce(): List<BrowserProfile> = profileDao.getAllOnce()

    suspend fun getProfileById(id: Long): BrowserProfile? = profileDao.getById(id)

    suspend fun updateGoogleSession(
        id: Long,
        cookies: String,
        email: String,
        isLoggedIn: Boolean,
        sapisid: String,
        sapisid1p: String,
        sapisid3p: String,
        ouid: String,
        authUser: String
    ) {
        profileDao.updateGoogleSession(
            id = id,
            cookies = cookies,
            email = email,
            loggedIn = isLoggedIn,
            sapisid = sapisid,
            sapisid1p = sapisid1p,
            sapisid3p = sapisid3p,
            ouid = ouid,
            authUser = authUser.ifBlank { "0" },
            timestamp = System.currentTimeMillis()
        )
    }

    // Multi-CSV Operations (Appends new CSV dataset without erasing existing ones)
    suspend fun addCsvDataset(name: String, parsedRows: List<CsvRowEntity>): Long {
        val datasetId = csvDatasetDao.insert(
            CsvDatasetEntity(
                name = name.trim().ifBlank { "data.csv" },
                rowCount = parsedRows.size
            )
        )
        val taggedRows = parsedRows.mapIndexed { idx, row ->
            row.copy(id = 0, datasetId = datasetId, rowIndex = idx)
        }
        csvRowDao.insertAll(taggedRows)
        return datasetId
    }

    suspend fun upsertCsvDataset(
        name: String,
        parsedRows: List<CsvRowEntity>,
        overwriteExisting: Boolean
    ): Pair<Long, Boolean> {
        val cleanName = name.trim().ifBlank { "data.csv" }
        if (overwriteExisting) {
            val match = csvDatasetDao.getAllOnce().firstOrNull {
                it.name.trim().equals(cleanName, ignoreCase = true)
            }
            if (match != null) {
                updateCsvDatasetRaw(match.id, cleanName, parsedRows)
                return match.id to true
            }
        }
        val newId = addCsvDataset(cleanName, parsedRows)
        return newId to false
    }

    suspend fun getCsvDatasetsOnce(): List<CsvDatasetEntity> = csvDatasetDao.getAllOnce()

    suspend fun getCsvRowsOnce(): List<CsvRowEntity> = csvRowDao.getAllOnce()

    suspend fun getCsvRowsForDataset(datasetId: Long): List<CsvRowEntity> =
        csvRowDao.getByDatasetOnce(datasetId)

    suspend fun updateCsvRowStatus(id: Long, status: String) = csvRowDao.updateStatus(id, status)

    suspend fun updateCsvRow(row: CsvRowEntity) {
        csvRowDao.update(row)
    }

    suspend fun addCsvRow(
        datasetId: Long,
        email: String,
        nama: String,
        nomor: String,
        fotoKendaraan: String,
        status: String = "PENDING"
    ): Long {
        val existing = csvRowDao.getByDatasetOnce(datasetId)
        val newId = csvRowDao.insert(
            CsvRowEntity(
                datasetId = datasetId,
                rowIndex = existing.size,
                email = email.trim(),
                nama = nama.trim(),
                nomor = nomor.trim(),
                fotoKendaraan = fotoKendaraan.trim(),
                status = status
            )
        )
        csvDatasetDao.updateRowCount(datasetId, existing.size + 1)
        return newId
    }

    suspend fun deleteCsvRow(row: CsvRowEntity) {
        csvRowDao.deleteById(row.id)
        val remaining = csvRowDao.getByDatasetOnce(row.datasetId)
            .sortedBy { it.rowIndex }
            .mapIndexed { idx, item -> item.copy(rowIndex = idx) }
        if (remaining.isNotEmpty()) {
            csvRowDao.insertAll(remaining)
        }
        csvDatasetDao.updateRowCount(row.datasetId, remaining.size)
        val maxIdx = (remaining.size - 1).coerceAtLeast(0)
        profileDao.getAllOnce().forEach { prof ->
            if (prof.selectedCsvDatasetId == row.datasetId && prof.selectedCsvRowIndex > maxIdx) {
                profileDao.updateSelectedCsvRowIndex(prof.id, maxIdx)
            }
        }
    }

    suspend fun updateCsvDatasetRaw(
        datasetId: Long,
        newName: String,
        parsedRows: List<CsvRowEntity>
    ) {
        val current = csvDatasetDao.getById(datasetId) ?: return
        val cleanName = newName.trim().ifBlank { current.name }
        csvDatasetDao.updateMetadata(datasetId, cleanName, parsedRows.size)
        csvRowDao.deleteByDataset(datasetId)
        val taggedRows = parsedRows.mapIndexed { idx, row ->
            row.copy(id = 0, datasetId = datasetId, rowIndex = idx)
        }
        if (taggedRows.isNotEmpty()) {
            csvRowDao.insertAll(taggedRows)
        }
        val maxIdx = (taggedRows.size - 1).coerceAtLeast(0)
        profileDao.getAllOnce().forEach { prof ->
            if (prof.selectedCsvDatasetId == datasetId && prof.selectedCsvRowIndex > maxIdx) {
                profileDao.updateSelectedCsvRowIndex(prof.id, maxIdx)
            }
        }
    }

    suspend fun deleteCsvDataset(datasetId: Long) {
        profileDao.clearCsvAssignmentForDataset(datasetId)
        csvRowDao.deleteByDataset(datasetId)
        csvDatasetDao.deleteById(datasetId)
    }

    suspend fun clearAllCsvDatasets() {
        profileDao.getAllOnce().forEach { profileDao.updateSelectedCsv(it.id, 0L, 0) }
        csvRowDao.clearAll()
        csvDatasetDao.clearAll()
    }

    suspend fun insertReport(report: ApiReportEntity) = reportDao.insertReport(report)

    suspend fun getAllReportsOnce(): List<ApiReportEntity> = reportDao.getAllReportsOnce()

    suspend fun getReportCount(): Int = reportDao.getReportCount()

    suspend fun getSuccessReportCount(): Int = reportDao.getSuccessReportCount()

    suspend fun getAllReportIds(): List<Long> = reportDao.getAllReportIds()

    suspend fun getReportsByIds(ids: List<Long>): List<ApiReportEntity> = reportDao.getReportsByIds(ids)

    suspend fun getReportById(id: Long): ApiReportEntity? = reportDao.getReportById(id)

    suspend fun insertActivityLog(tag: String, message: String) =
        reportDao.insertActivityLog(ActivityLogEntity(tag = tag, message = message))

    suspend fun getAllActivityLogsOnce(): List<ActivityLogEntity> =
        reportDao.getAllActivityLogsOnce()

    suspend fun getActivityLogCount(): Int = reportDao.getActivityLogCount()

    suspend fun getActivityLogsAfterId(afterId: Long, limit: Int): List<ActivityLogEntity> =
        reportDao.getActivityLogsAfterId(afterId, limit)

    suspend fun clearAllReportsAndLogs() {
        reportDao.clearReports()
        reportDao.clearActivityLogs()
        csvRowDao.resetAllStatuses()
    }
}
