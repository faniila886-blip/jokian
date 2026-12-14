package com.example.data.repository

import com.example.data.local.BrowserProfileDao
import com.example.data.local.CsvRowDao
import com.example.data.local.ReportDao
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvRowEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class VeloRepository(
    private val profileDao: BrowserProfileDao,
    private val csvRowDao: CsvRowDao,
    private val reportDao: ReportDao
) {
    val profilesFlow: Flow<List<BrowserProfile>> = profileDao.observeAll()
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

    suspend fun replaceCsvRows(rows: List<CsvRowEntity>) {
        csvRowDao.clearAll()
        csvRowDao.insertAll(rows)
    }

    suspend fun getCsvRowsOnce(): List<CsvRowEntity> = csvRowDao.getAllOnce()

    suspend fun updateCsvRowStatus(id: Long, status: String) = csvRowDao.updateStatus(id, status)

    suspend fun clearCsvRows() = csvRowDao.clearAll()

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
