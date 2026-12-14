package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "api_reports")
data class ApiReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val profileName: String,
    val rowNumber: Int,
    val totalRows: Int,
    val email: String,
    val nama: String,
    val nomor: String,
    val phase: String,
    val attempt: Int,
    val maxAttempts: Int,
    val durationMs: Long?,
    val requestUrl: String,
    val finalUrl: String,
    val statusCode: Int,
    val statusText: String,
    val outcome: String, // SUKSES / GAGAL
    val kind: String,
    val detail: String,
    val hasTok: Boolean,
    val hasTag: Boolean,
    val sentKeys: String,
    val responseHeaders: String,
    val responseBody: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "activity_logs")
data class ActivityLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tag: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)
