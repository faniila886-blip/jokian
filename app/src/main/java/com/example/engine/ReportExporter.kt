package com.example.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DataStatusEntry(
    val rowId: Long,
    val csvName: String,
    val nama: String,
    val nomor: String,
    val isSuccess: Boolean
) {
    val statusLabel: String get() = if (isSuccess) "SUKSES" else "GAGAL"
}

object ReportExporter {

    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val msFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fileStampFmt = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US)

    fun buildStatusEntries(
        csvDatasets: List<CsvDatasetEntity>,
        csvRows: List<CsvRowEntity>
    ): List<DataStatusEntry> {
        val datasetNameMap = csvDatasets.associate { it.id to it.name }
        val datasetOrderMap = csvDatasets.mapIndexed { idx, ds -> ds.id to idx }.toMap()

        return csvRows
            .filter { row ->
                val st = row.status.trim().uppercase(Locale.US)
                st == "SUCCESS" || st == "FAILED"
            }
            .sortedWith(
                compareBy<CsvRowEntity>(
                    { if (it.status.trim().equals("SUCCESS", ignoreCase = true)) 0 else 1 },
                    { datasetOrderMap[it.datasetId] ?: Int.MAX_VALUE },
                    { it.rowIndex }
                )
            )
            .map { row ->
                val csvName = datasetNameMap[row.datasetId]?.takeIf { it.isNotBlank() }
                    ?: if (row.datasetId > 0L) "CSV #${row.datasetId}" else "-"
                DataStatusEntry(
                    rowId = row.id,
                    csvName = csvName,
                    nama = row.nama.trim().ifBlank { "-" },
                    nomor = row.nomor.trim().ifBlank { "-" },
                    isSuccess = row.status.trim().equals("SUCCESS", ignoreCase = true)
                )
            }
    }

    fun exportAndShareBothFiles(
        context: Context,
        reports: List<ApiReportEntity>,
        activityLogs: List<ActivityLogEntity>,
        settings: AppSettings,
        totalRows: Int,
        csvDatasets: List<CsvDatasetEntity> = emptyList(),
        csvRows: List<CsvRowEntity> = emptyList()
    ): Boolean {
        val statusEntries = buildStatusEntries(csvDatasets, csvRows)
        if (reports.isEmpty() && activityLogs.isEmpty() && statusEntries.isEmpty()) return false

        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        val stamp = fileStampFmt.format(Date())
        val uris = ArrayList<Uri>()

        if (statusEntries.isNotEmpty()) {
            val statusFile = File(dir, "laporan_status_data_$stamp.txt")
            statusFile.writeText(buildStatusDataFileContent(statusEntries))
            uris.add(
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    statusFile
                )
            )
        }

        if (reports.isNotEmpty()) {
            val reportFile = File(dir, "laporan_respon_server_$stamp.txt")
            reportFile.writeText(buildReportFileContent(reports))
            uris.add(
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    reportFile
                )
            )
        }

        if (activityLogs.isNotEmpty()) {
            val logFile = File(dir, "log_kegiatan_bot_$stamp.txt")
            logFile.writeText(buildActivityLogFileContent(activityLogs, settings, totalRows))
            uris.add(
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    logFile
                )
            )
        }

        if (uris.isEmpty()) return false

        val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Simpan / Bagikan Laporan (${uris.size} File)")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }

    private fun buildStatusDataFileContent(entries: List<DataStatusEntry>): String {
        val suksesList = entries.filter { it.isSuccess }
        val gagalList = entries.filter { !it.isSuccess }
        val sb = StringBuilder()
        sb.appendLine("================================================================================")
        sb.appendLine("LAPORAN STATUS DATA (SUKSES & GAGAL) - GFORM JOKI BY RICH (WA: 085155369470)")
        sb.appendLine("Waktu Generate : ${timeFmt.format(Date())}")
        sb.appendLine("Total Data     : ${entries.size} (SUKSES: ${suksesList.size} | GAGAL: ${gagalList.size})")
        sb.appendLine("================================================================================\n")

        sb.appendLine("--- SUKSES (${suksesList.size}) ---")
        if (suksesList.isEmpty()) {
            sb.appendLine("(tidak ada data)\n")
        } else {
            suksesList.forEachIndexed { idx, item ->
                sb.appendLine("${idx + 1}. NAMA CSV     : ${item.csvName}")
                sb.appendLine("   NAMA         : ${item.nama}")
                sb.appendLine("   NO KENDARAAN : ${item.nomor}")
                sb.appendLine("   STATUS       : ${item.statusLabel}")
                sb.appendLine()
            }
        }

        sb.appendLine("--- GAGAL (${gagalList.size}) ---")
        if (gagalList.isEmpty()) {
            sb.appendLine("(tidak ada data)\n")
        } else {
            gagalList.forEachIndexed { idx, item ->
                sb.appendLine("${idx + 1}. NAMA CSV     : ${item.csvName}")
                sb.appendLine("   NAMA         : ${item.nama}")
                sb.appendLine("   NO KENDARAAN : ${item.nomor}")
                sb.appendLine("   STATUS       : ${item.statusLabel}")
                sb.appendLine()
            }
        }
        return sb.toString()
    }

    private fun buildReportFileContent(reports: List<ApiReportEntity>): String {
        val okCount = reports.count { it.outcome == "SUKSES" }
        val sb = StringBuilder()
        sb.appendLine("================================================================================")
        sb.appendLine("LAPORAN SEMUA RESPON SERVER (SUKSES & GAGAL) - GFORM JOKI BY RICH")
        sb.appendLine("Waktu Generate : ${timeFmt.format(Date())}")
        sb.appendLine("Total Respon   : ${reports.size} (SUKSES: $okCount | GAGAL/NON-SUKSES: ${reports.size - okCount})")
        sb.appendLine("================================================================================\n")

        reports.forEachIndexed { idx, e ->
            val dur = e.durationMs?.let { " | Durasi: $it ms" }.orEmpty()
            sb.appendLine("--------------------------------------------------------------------------------")
            sb.appendLine("#${idx + 1} [${e.outcome}] | Profile: ${e.profileName} | Baris CSV: ${e.rowNumber}/${e.totalRows} | Waktu: ${timeFmt.format(Date(e.timestamp))}$dur")
            sb.appendLine("Data CSV     : EMAIL=${e.email} | NAMA=${e.nama} | NOMOR=${e.nomor}")
            sb.appendLine("Tahap        : ${e.phase} (Percobaan ${e.attempt}/${e.maxAttempts})")
            sb.appendLine("Request URL  : ${e.requestUrl}")
            sb.appendLine("Final URL    : ${e.finalUrl}")
            sb.appendLine("Respon Status: HTTP ${e.statusCode} ${e.statusText}".trim())
            sb.appendLine("Klasifikasi  : ${e.kind}")
            sb.appendLine("Detail       : ${e.detail.ifBlank { "-" }}")
            if (e.sentKeys.isNotBlank()) {
                sb.appendLine("Payload Keys : tok=${e.hasTok} tag=${e.hasTag} [${e.sentKeys}]")
            }
            sb.appendLine("--- RESPONSE HEADERS ---")
            sb.appendLine(e.responseHeaders.ifBlank { "(kosong)" })
            sb.appendLine("--- RESPONSE BODY LENGKAP (${e.responseBody.length} chars) ---")
            sb.appendLine(e.responseBody.ifBlank { "(response body kosong)" })
            sb.appendLine("--- AKHIR #${idx + 1} ---\n")
        }
        return sb.toString()
    }

    private fun buildActivityLogFileContent(
        logs: List<ActivityLogEntity>,
        settings: AppSettings,
        totalRows: Int
    ): String {
        val sb = StringBuilder()
        sb.appendLine("================================================================================")
        sb.appendLine("LOG KEGIATAN DETAIL BOT - GFORM JOKI BY RICH (WA: 085155369470)")
        sb.appendLine("Waktu Generate : ${timeFmt.format(Date())}")
        sb.appendLine("Mode Spam      : ${if (settings.spamMode) "MODE NGENGKEL AKTIF" else "MODE NGENGKEL NONAKTIF"}")
        sb.appendLine("Progress CSV   : ${settings.currentCsvIndex.coerceAtMost(totalRows)}/$totalRows baris")
        sb.appendLine("Total Entri Log: ${logs.size} baris aktivitas")
        sb.appendLine("================================================================================\n")

        logs.forEach { entry ->
            sb.appendLine("[${msFmt.format(Date(entry.timestamp))}] [${entry.tag}] ${entry.message}")
        }
        return sb.toString()
    }
}
