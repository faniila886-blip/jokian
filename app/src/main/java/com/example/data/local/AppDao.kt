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
import com.example.data.model.CsvDatasetEntity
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

    @Query("UPDATE browser_profiles SET selectedCsvDatasetId = :datasetId, selectedCsvRowIndex = :rowIndex WHERE id = :id")
    suspend fun updateSelectedCsv(id: Long, datasetId: Long, rowIndex: Int)

    @Query("UPDATE browser_profiles SET selectedCsvRowIndex = :rowIndex WHERE id = :id")
    suspend fun updateSelectedCsvRowIndex(id: Long, rowIndex: Int)

    @Query("UPDATE browser_profiles SET selectedCsvDatasetId = 0, selectedCsvRowIndex = 0 WHERE selectedCsvDatasetId = :datasetId")
    suspend fun clearCsvAssignmentForDataset(datasetId: Long)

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
interface CsvDatasetDao {
    @Query("SELECT * FROM csv_datasets ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<CsvDatasetEntity>>

    @Query("SELECT * FROM csv_datasets ORDER BY createdAt DESC, id DESC")
    suspend fun getAllOnce(): List<CsvDatasetEntity>

    @Query("SELECT * FROM csv_datasets WHERE id = :id")
    suspend fun getById(id: Long): CsvDatasetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(dataset: CsvDatasetEntity): Long

    @Query("UPDATE csv_datasets SET name = :name, rowCount = :rowCount WHERE id = :id")
    suspend fun updateMetadata(id: Long, name: String, rowCount: Int)

    @Query("UPDATE csv_datasets SET rowCount = :rowCount WHERE id = :id")
    suspend fun updateRowCount(id: Long, rowCount: Int)

    @Query("DELETE FROM csv_datasets WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM csv_datasets")
    suspend fun clearAll()
}

@Dao
interface CsvRowDao {
    @Query("SELECT * FROM csv_rows ORDER BY datasetId ASC, rowIndex ASC")
    fun observeAll(): Flow<List<CsvRowEntity>>

    @Query("SELECT * FROM csv_rows WHERE datasetId = :datasetId ORDER BY rowIndex ASC")
    fun observeByDataset(datasetId: Long): Flow<List<CsvRowEntity>>

    @Query("SELECT * FROM csv_rows WHERE datasetId = :datasetId ORDER BY rowIndex ASC")
    suspend fun getByDatasetOnce(datasetId: Long): List<CsvRowEntity>

    @Query("SELECT * FROM csv_rows ORDER BY datasetId ASC, rowIndex ASC")
    suspend fun getAllOnce(): List<CsvRowEntity>

    @Query("SELECT COUNT(*) FROM csv_rows")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: CsvRowEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<CsvRowEntity>)

    @Update
    suspend fun update(row: CsvRowEntity)

    @Query("UPDATE csv_rows SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("UPDATE csv_rows SET status = 'PENDING'")
    suspend fun resetAllStatuses()

    @Query("DELETE FROM csv_rows WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM csv_rows WHERE datasetId = :datasetId")
    suspend fun deleteByDataset(datasetId: Long)

    @Query("DELETE FROM csv_rows")
    suspend fun clearAll()
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM api_reports ORDER BY id DESC LIMIT 300")
    fun observeRecentReports(): Flow<List<ApiReportEntity>>

    @Query("SELECT * FROM api_reports ORDER BY id ASC")
    suspend fun getAllReportsOnce(): List<ApiReportEntity>

    @Query("SELECT COUNT(*) FROM api_reports")
    suspend fun getReportCount(): Int

    @Query("SELECT COUNT(*) FROM api_reports WHERE outcome = 'SUKSES'")
    suspend fun getSuccessReportCount(): Int

    @Query("SELECT id FROM api_reports ORDER BY id ASC")
    suspend fun getAllReportIds(): List<Long>

    @Query("SELECT * FROM api_reports WHERE id IN (:ids) ORDER BY id ASC")
    suspend fun getReportsByIds(ids: List<Long>): List<ApiReportEntity>

    @Query("SELECT * FROM api_reports WHERE id = :id LIMIT 1")
    suspend fun getReportById(id: Long): ApiReportEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReport(report: ApiReportEntity): Long

    @Query("DELETE FROM api_reports")
    suspend fun clearReports()

    @Query("SELECT * FROM activity_logs ORDER BY id DESC LIMIT 500")
    fun observeRecentActivityLogs(): Flow<List<ActivityLogEntity>>

    @Query("SELECT * FROM activity_logs ORDER BY id ASC")
    suspend fun getAllActivityLogsOnce(): List<ActivityLogEntity>

    @Query("SELECT COUNT(*) FROM activity_logs")
    suspend fun getActivityLogCount(): Int

    @Query("SELECT * FROM activity_logs WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getActivityLogsAfterId(afterId: Long, limit: Int): List<ActivityLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertActivityLog(entry: ActivityLogEntity): Long

    @Query("DELETE FROM activity_logs")
    suspend fun clearActivityLogs()
}
