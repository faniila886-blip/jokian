package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "csv_datasets")
data class CsvDatasetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val rowCount: Int,
    val createdAt: Long = System.currentTimeMillis()
)
