package com.example.engine

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.model.ApiReportEntity
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.data.repository.VeloRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class DataStatusEntry(
    val rowId: Long,
    val csvName: String,
    val nama: String,
    val nomor: String,
    val isSuccess: Boolean
) {
    val statusLabel: String get() = if (isSuccess) "SUKSES" else "GAGAL"
}

enum class ReportExportMode {
    STATUS_ONLY,
    LOGS_AND_REPORTS,
    ALL
}

sealed class ReportExportResult {
    data object Empty : ReportExportResult()
    data object Busy : ReportExportResult()
    data class Success(
        val fileCount: Int,
        val savedToDownloadsCount: Int,
        val savedLocation: String?,
        val shareLaunched: Boolean
    ) : ReportExportResult()

    data class Error(val message: String) : ReportExportResult()
}

object ReportExporter {

    private const val TAG = "ReportExporter"
    private const val DOWNLOAD_SUBDIR = "GFormJoki"
    private const val REPORT_CHUNK_SIZE = 10
    private const val LOG_PAGE_SIZE = 500
    private const val CACHE_TTL_MS = 30 * 60 * 1000L

    private val isExporting = AtomicBoolean(false)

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

    suspend fun exportAndShareReports(
        context: Context,
        repository: VeloRepository,
        settings: AppSettings,
        mode: ReportExportMode = ReportExportMode.ALL
    ): ReportExportResult {
        if (!isExporting.compareAndSet(false, true)) {
            return ReportExportResult.Busy
        }
        val includeStatus = mode == ReportExportMode.STATUS_ONLY || mode == ReportExportMode.ALL
        val includeReports = mode == ReportExportMode.LOGS_AND_REPORTS || mode == ReportExportMode.ALL
        val includeLogs = mode == ReportExportMode.LOGS_AND_REPORTS || mode == ReportExportMode.ALL
        val appContext = context.applicationContext
        return try {
            val generated = withContext(Dispatchers.IO) {
                val datasets = if (includeStatus) repository.getCsvDatasetsOnce() else emptyList()
                val rows = if (includeStatus || includeLogs) repository.getCsvRowsOnce() else emptyList()
                val statusEntries = if (includeStatus) buildStatusEntries(datasets, rows) else emptyList()
                val reportCount = if (includeReports) runCatching { repository.getReportCount() }.getOrDefault(0) else 0
                val logCount = if (includeLogs) runCatching { repository.getActivityLogCount() }.getOrDefault(0) else 0

                if (statusEntries.isEmpty() && reportCount <= 0 && logCount <= 0) {
                    return@withContext null
                }

                val dir = File(appContext.cacheDir, "reports").apply { mkdirs() }
                pruneOldCacheFiles(dir)

                val now = Date()
                val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                val msFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(now)
                val generatedAt = timeFmt.format(now)

                val files = mutableListOf<File>()

                if (includeStatus && statusEntries.isNotEmpty()) {
                    val statusFile = File(dir, "laporan_status_data_$stamp.txt")
                    writeStatusDataFile(statusFile, statusEntries, generatedAt)
                    files.add(statusFile)
                }

                if (includeReports && reportCount > 0) {
                    val reportFile = File(dir, "laporan_respon_server_$stamp.txt")
                    writeReportFileStreaming(reportFile, repository, reportCount, generatedAt, timeFmt)
                    files.add(reportFile)
                }

                if (includeLogs && logCount > 0) {
                    val logFile = File(dir, "log_kegiatan_bot_$stamp.txt")
                    writeActivityLogFileStreaming(logFile, repository, logCount, settings, rows.size, generatedAt, msFmt)
                    files.add(logFile)
                }

                if (files.isEmpty()) return@withContext null

                var savedCount = 0
                var savedLocation: String? = null
                for (file in files) {
                    val loc = saveCopyToDownloads(appContext, file)
                    if (loc != null) {
                        savedCount++
                        if (savedLocation == null) savedLocation = loc
                    }
                }

                GeneratedBatch(files = files, savedCount = savedCount, savedLocation = savedLocation)
            } ?: return ReportExportResult.Empty

            val shareLaunched = withContext(Dispatchers.Main) {
                launchShareChooser(context, appContext, generated.files, mode)
            }

            if (generated.savedCount == 0 && !shareLaunched) {
                ReportExportResult.Error("Gagal menyimpan atau membuka menu bagikan laporan.")
            } else {
                ReportExportResult.Success(
                    fileCount = generated.files.size,
                    savedToDownloadsCount = generated.savedCount,
                    savedLocation = generated.savedLocation,
                    shareLaunched = shareLaunched
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Gagal mengekspor laporan", t)
            ReportExportResult.Error(t.message?.takeIf { it.isNotBlank() } ?: "Terjadi kesalahan saat mengekspor laporan.")
        } finally {
            isExporting.set(false)
        }
    }

    private data class GeneratedBatch(
        val files: List<File>,
        val savedCount: Int,
        val savedLocation: String?
    )

    private fun pruneOldCacheFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - CACHE_TTL_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    fun buildStatusDataText(
        entries: List<DataStatusEntry>,
        generatedAt: String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    ): String {
        val suksesList = entries.filter { it.isSuccess }
        val gagalList = entries.filter { !it.isSuccess }
        val sb = StringBuilder()
        sb.appendLine("================================================================================")
        sb.appendLine("LAPORAN STATUS DATA (SUKSES & GAGAL) - GFORM JOKI BY RICH")
        sb.appendLine("Waktu Generate : $generatedAt")
        sb.appendLine("Total Data     : ${entries.size} (SUKSES: ${suksesList.size} | GAGAL: ${gagalList.size})")
        sb.appendLine("================================================================================")
        sb.appendLine()

        sb.appendLine("--- SUKSES (${suksesList.size}) ---")
        if (suksesList.isEmpty()) {
            sb.appendLine("(tidak ada data)")
            sb.appendLine()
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
            sb.appendLine("(tidak ada data)")
            sb.appendLine()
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

    private fun writeStatusDataFile(
        file: File,
        entries: List<DataStatusEntry>,
        generatedAt: String
    ) {
        val content = buildStatusDataText(entries, generatedAt)
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)).use { w ->
            w.write(content)
        }
    }

    private suspend fun writeReportFileStreaming(
        file: File,
        repository: VeloRepository,
        totalCount: Int,
        generatedAt: String,
        timeFmt: SimpleDateFormat
    ) {
        val okCount = runCatching { repository.getSuccessReportCount() }.getOrDefault(0)
        val allIds = runCatching { repository.getAllReportIds() }.getOrDefault(emptyList())
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)).use { w ->
            w.writeLine("================================================================================")
            w.writeLine("LAPORAN SEMUA RESPON SERVER (SUKSES & GAGAL) - GFORM JOKI BY RICH")
            w.writeLine("Waktu Generate : $generatedAt")
            w.writeLine("Total Respon   : $totalCount (SUKSES: $okCount | GAGAL/NON-SUKSES: ${(totalCount - okCount).coerceAtLeast(0)})")
            w.writeLine("================================================================================")
            w.newLine()

            var index = 0
            for (chunk in allIds.chunked(REPORT_CHUNK_SIZE)) {
                val batch = try {
                    repository.getReportsByIds(chunk)
                } catch (t: Throwable) {
                    Log.w(TAG, "Gagal baca batch laporan, fallback per ID", t)
                    null
                }
                if (batch != null) {
                    for (entry in batch) {
                        index++
                        writeSingleReport(w, index, entry, timeFmt)
                    }
                } else {
                    for (id in chunk) {
                        index++
                        val single = try {
                            repository.getReportById(id)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Baris laporan #$id dilewati (terlalu besar / rusak)", t)
                            null
                        }
                        if (single != null) {
                            writeSingleReport(w, index, single, timeFmt)
                        } else {
                            w.writeLine("--------------------------------------------------------------------------------")
                            w.writeLine("#$index [DILEWATI] | ID=$id | Response body melebihi batas pembacaan SQLite.")
                            w.writeLine("--- AKHIR #$index ---")
                            w.newLine()
                        }
                    }
                }
            }
        }
    }

    private fun writeSingleReport(
        w: BufferedWriter,
        index: Int,
        e: ApiReportEntity,
        timeFmt: SimpleDateFormat
    ) {
        val dur = e.durationMs?.let { " | Durasi: $it ms" }.orEmpty()
        w.writeLine("--------------------------------------------------------------------------------")
        w.writeLine("#$index [${e.outcome}] | Profile: ${e.profileName} | Baris CSV: ${e.rowNumber}/${e.totalRows} | Waktu: ${timeFmt.format(Date(e.timestamp))}$dur")
        w.writeLine("Data CSV     : EMAIL=${e.email} | NAMA=${e.nama} | NOMOR=${e.nomor}")
        w.writeLine("Tahap        : ${e.phase} (Percobaan ${e.attempt}/${e.maxAttempts})")
        w.writeLine("Request URL  : ${e.requestUrl}")
        w.writeLine("Final URL    : ${e.finalUrl}")
        w.writeLine("Respon Status: HTTP ${e.statusCode} ${e.statusText}".trim())
        w.writeLine("Klasifikasi  : ${e.kind}")
        w.writeLine("Detail       : ${e.detail.ifBlank { "-" }}")
        if (e.sentKeys.isNotBlank()) {
            w.writeLine("Payload Keys : tok=${e.hasTok} tag=${e.hasTag} [${e.sentKeys}]")
        }
        w.writeLine("--- RESPONSE HEADERS ---")
        w.writeLine(e.responseHeaders.ifBlank { "(kosong)" })
        w.writeLine("--- RESPONSE BODY LENGKAP (${e.responseBody.length} chars) ---")
        w.writeLine(e.responseBody.ifBlank { "(response body kosong)" })
        w.writeLine("--- AKHIR #$index ---")
        w.newLine()
    }

    private suspend fun writeActivityLogFileStreaming(
        file: File,
        repository: VeloRepository,
        totalLogs: Int,
        settings: AppSettings,
        totalRows: Int,
        generatedAt: String,
        msFmt: SimpleDateFormat
    ) {
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)).use { w ->
            w.writeLine("================================================================================")
            w.writeLine("LOG KEGIATAN DETAIL BOT - GFORM JOKI BY RICH")
            w.writeLine("Waktu Generate : $generatedAt")
            w.writeLine("Mode Spam      : ${if (settings.spamMode) "MODE NGENGKEL AKTIF" else "MODE NGENGKEL NONAKTIF"}")
            w.writeLine("Progress CSV   : ${settings.currentCsvIndex.coerceAtMost(totalRows)}/$totalRows baris")
            w.writeLine("Total Entri Log: $totalLogs baris aktivitas")
            w.writeLine("================================================================================")
            w.newLine()

            var afterId = 0L
            while (true) {
                val page = repository.getActivityLogsAfterId(afterId, LOG_PAGE_SIZE)
                if (page.isEmpty()) break
                for (entry in page) {
                    w.writeLine("[${msFmt.format(Date(entry.timestamp))}] [${entry.tag}] ${entry.message}")
                    if (entry.id > afterId) afterId = entry.id
                }
                if (page.size < LOG_PAGE_SIZE) break
            }
        }
    }

    private fun saveCopyToDownloads(appContext: Context, sourceFile: File): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, sourceFile.name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBDIR")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    resolver.openOutputStream(uri, "w")?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    } ?: run {
                        runCatching { resolver.delete(uri, null, null) }
                        return null
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    "Download/$DOWNLOAD_SUBDIR"
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    Log.w(TAG, "Gagal menulis ke MediaStore Downloads: ${sourceFile.name}", t)
                    null
                }
            } else {
                val extBase = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
                val outDir = File(extBase, DOWNLOAD_SUBDIR).apply { mkdirs() }
                val dest = File(outDir, sourceFile.name)
                sourceFile.inputStream().use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                "Android/data/${appContext.packageName}/files/Download/$DOWNLOAD_SUBDIR"
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Gagal menyimpan salinan laporan: ${sourceFile.name}", t)
            null
        }
    }

    private fun launchShareChooser(
        context: Context,
        appContext: Context,
        files: List<File>,
        mode: ReportExportMode
    ): Boolean {
        if (files.isEmpty()) return false
        return try {
            val authority = "${appContext.packageName}.fileprovider"
            val uris = ArrayList<Uri>(files.size)
            for (file in files) {
                uris.add(FileProvider.getUriForFile(appContext, authority, file))
            }

            val clipData = ClipData.newUri(appContext.contentResolver, "Laporan GForm Joki", uris[0]).apply {
                for (i in 1 until uris.size) {
                    addItem(ClipData.Item(uris[i]))
                }
            }

            val shareIntent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "text/plain"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }.apply {
                this.clipData = clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val chooserTitle = when (mode) {
                ReportExportMode.STATUS_ONLY -> "Bagikan Status Data (${uris.size} File)"
                ReportExportMode.LOGS_AND_REPORTS -> "Bagikan Log & Respon (${uris.size} File)"
                ReportExportMode.ALL -> "Simpan / Bagikan Laporan (${uris.size} File)"
            }
            val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
                this.clipData = clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val activity = findActivity(context)
            if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                activity.startActivity(chooser)
            } else {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(chooser)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Gagal membuka menu bagikan laporan", t)
            false
        }
    }

    private fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun BufferedWriter.writeLine(text: String) {
        write(text)
        newLine()
    }
}
