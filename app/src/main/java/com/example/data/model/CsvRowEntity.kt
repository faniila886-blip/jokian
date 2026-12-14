package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "csv_rows")
data class CsvRowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rowIndex: Int,
    val email: String,
    val nama: String,
    val nomor: String,
    val fotoKendaraan: String,
    val status: String = "PENDING" // PENDING, SUCCESS, FAILED
)
