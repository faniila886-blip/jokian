package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvRowEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BrowserProfileDao {
    @Query("SELECT * FROM browser_profiles ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<BrowserProfile>>

    @Query("SELECT * FROM browser_profiles ORDER BY createdAt ASC")
    suspend fun getAllOnce(): List<BrowserProfile>

    @Query("SELECT * FROM browser_profiles WHERE isEnabledForBurst = 1 ORDER BY createdAt ASC")
    suspend fun getEnabledOnce(): List<BrowserProfile>

    @Query("SELECT * FROM browser_profiles WHERE id = :id")
    suspend fun getById(id: Long): BrowserProfile?

    @Query("SELECT * FROM browser_profiles WHERE id = :id")
    fun observeById(id: Long): Flow<BrowserProfile?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: BrowserProfile): Long

    @Update
    suspend fun update(profile: BrowserProfile)

    @Delete
    suspend fun delete(profile: BrowserProfile)

    @Query("UPDATE browser_profiles SET isEnabledForBurst = :enabled WHERE id = :id")
    suspend fun setEnabledForBurst(id: Long, enabled: Boolean)

    @Query(
        """
        UPDATE browser_profiles 
        SET capturedCookies = :cookies,
            googleEmail = :email,
            isLoggedIn = :loggedIn,
            sapisid = :sapisid,
            sapisid1p = :sapisid1p,
            sapisid3p = :sapisid3p,
            ouid = :ouid,
            authUser = :authUser,
            lastLoginAt = :timestamp
        WHERE id = :id
        """
    )
    suspend fun updateGoogleSession(
        id: Long,
        cookies: String,
        email: String,
        loggedIn: Boolean,
        sapisid: String,
        sapisid1p: String,
        sapisid3p: String,
        ouid: String,
        authUser: String,
        timestamp: Long
    )
}

@Dao
interface CsvRowDao {
    @Query("SELECT * FROM csv_rows ORDER BY rowIndex ASC")
    fun observeAll(): Flow<List<CsvRowEntity>>

    @Query("SELECT * FROM csv_rows ORDER BY rowIndex ASC")
    suspend fun getAllOnce(): List<CsvRowEntity>

    @Query("SELECT COUNT(*) FROM csv_rows")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<CsvRowEntity>)

    @Query("UPDATE csv_rows SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("DELETE FROM csv_rows")
    suspend fun clearAll()
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM api_reports ORDER BY id DESC LIMIT 300")
    fun observeRecentReports(): Flow<List<ApiReportEntity>>

    @Query("SELECT * FROM api_reports ORDER BY id ASC")
    suspend fun getAllReportsOnce(): List<ApiReportEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReport(report: ApiReportEntity): Long

    @Query("DELETE FROM api_reports")
    suspend fun clearReports()

    @Query("SELECT * FROM activity_logs ORDER BY id DESC LIMIT 500")
    fun observeRecentActivityLogs(): Flow<List<ActivityLogEntity>>

    @Query("SELECT * FROM activity_logs ORDER BY id ASC")
    suspend fun getAllActivityLogsOnce(): List<ActivityLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertActivityLog(entry: ActivityLogEntity): Long

    @Query("DELETE FROM activity_logs")
    suspend fun clearActivityLogs()
}
