package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity

@Database(
    entities = [
        BrowserProfile::class,
        CsvDatasetEntity::class,
        CsvRowEntity::class,
        ApiReportEntity::class,
        ActivityLogEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun browserProfileDao(): BrowserProfileDao
    abstract fun csvDatasetDao(): CsvDatasetDao
    abstract fun csvRowDao(): CsvRowDao
    abstract fun reportDao(): ReportDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE browser_profiles ADD COLUMN selectedCsvDatasetId INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE browser_profiles ADD COLUMN selectedCsvRowIndex INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS csv_datasets (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        rowCount INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "ALTER TABLE csv_rows ADD COLUMN datasetId INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_csv_rows_datasetId ON csv_rows (datasetId)"
                )
                db.execSQL(
                    """
                    INSERT INTO csv_datasets (id, name, rowCount, createdAt)
                    SELECT 1, 'data_csv_tersimpan.csv', (SELECT COUNT(*) FROM csv_rows), 0
                    WHERE EXISTS (SELECT 1 FROM csv_rows LIMIT 1)
                    """.trimIndent()
                )
                db.execSQL("UPDATE csv_rows SET datasetId = 1 WHERE datasetId = 0")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "velorunner_gform_v2.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
