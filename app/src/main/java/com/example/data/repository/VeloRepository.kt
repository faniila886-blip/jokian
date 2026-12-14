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

    suspend fun getCsvDatasetsOnce(): List<CsvDatasetEntity> = csvDatasetDao.getAllOnce()

    suspend fun getCsvRowsOnce(): List<CsvRowEntity> = csvRowDao.getAllOnce()

    suspend fun getCsvRowsForDataset(datasetId: Long): List<CsvRowEntity> =
        csvRowDao.getByDatasetOnce(datasetId)

    suspend fun updateCsvRowStatus(id: Long, status: String) = csvRowDao.updateStatus(id, status)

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

    suspend fun insertActivityLog(tag: String, message: String) =
        reportDao.insertActivityLog(ActivityLogEntity(tag = tag, message = message))

    suspend fun getAllActivityLogsOnce(): List<ActivityLogEntity> =
        reportDao.getAllActivityLogsOnce()

    suspend fun clearAllReportsAndLogs() {
        reportDao.clearReports()
        reportDao.clearActivityLogs()
    }
}
