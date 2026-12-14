package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "csv_rows",
    indices = [Index(value = ["datasetId"])]
)
data class CsvRowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val datasetId: Long = 0,
    val rowIndex: Int,
    val email: String,
    val nama: String,
    val nomor: String,
    val fotoKendaraan: String,
    val status: String = "PENDING" // PENDING, SUCCESS, FAILED
)
