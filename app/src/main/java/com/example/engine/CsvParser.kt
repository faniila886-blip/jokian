package com.example.engine

import com.example.data.model.CsvRowEntity

object CsvParser {

    private fun detectDelimiter(text: String): Char {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        var commaCount = 0
        var semiCount = 0
        var tabCount = 0
        var inQuotes = false
        for (ch in firstLine) {
            when (ch) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) commaCount++
                ';' -> if (!inQuotes) semiCount++
                '\t' -> if (!inQuotes) tabCount++
            }
        }
        return when {
            semiCount > commaCount && semiCount >= tabCount -> ';'
            tabCount > commaCount && tabCount > semiCount -> '\t'
            else -> ','
        }
    }

    fun parse(text: String, datasetId: Long = 0L): List<CsvRowEntity> {
        val cleanText = text.removePrefix("\uFEFF")
        val delimiter = detectDelimiter(cleanText)
        val rawRows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < cleanText.length) {
            val ch = cleanText[i]
            val next = if (i + 1 < cleanText.length) cleanText[i + 1] else '\u0000'
            when {
                inQuotes -> {
                    if (ch == '"' && next == '"') {
                        field.append('"')
                        i++
                    } else if (ch == '"') {
                        inQuotes = false
                    } else {
                        field.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == delimiter -> {
                    row.add(field.toString().trim())
                    field.clear()
                }
                ch == '\r' && next == '\n' -> {
                    row.add(field.toString().trim())
                    if (row.any { it.isNotEmpty() }) rawRows.add(row)
                    row = mutableListOf()
                    field.clear()
                    i++
                }
                ch == '\n' || ch == '\r' -> {
                    row.add(field.toString().trim())
                    if (row.any { it.isNotEmpty() }) rawRows.add(row)
                    row = mutableListOf()
                    field.clear()
                }
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString().trim())
            if (row.any { it.isNotEmpty() }) rawRows.add(row)
        }

        if (rawRows.size < 2) return emptyList()
        val headers = rawRows[0].map { it.trim().uppercase() }

        fun findCol(rowValues: List<String>, vararg candidates: String): String {
            for (cand in candidates) {
                val idx = headers.indexOfFirst { it == cand.uppercase() }
                if (idx >= 0 && idx < rowValues.size) return rowValues[idx].trim()
            }
            for (cand in candidates) {
                val idx = headers.indexOfFirst { it.contains(cand.uppercase()) }
                if (idx >= 0 && idx < rowValues.size) return rowValues[idx].trim()
            }
            return ""
        }

        return rawRows.drop(1).mapIndexed { idx, values ->
            CsvRowEntity(
                datasetId = datasetId,
                rowIndex = idx,
                email = findCol(values, "EMAIL"),
                nama = findCol(values, "NAMA"),
                nomor = findCol(values, "NOMOR", "NO KENDARAAN", "PLAT"),
                fotoKendaraan = findCol(values, "FOTO KENDARAAN", "FOTO", "IMAGE"),
                status = "PENDING"
            )
        }
    }

    fun toCsvText(rows: List<CsvRowEntity>): String {
        val sb = StringBuilder()
        sb.appendLine("EMAIL,NAMA,NOMOR,FOTO KENDARAAN")
        rows.sortedBy { it.rowIndex }.forEach { row ->
            sb.append(escapeCsvField(row.email)).append(',')
            sb.append(escapeCsvField(row.nama)).append(',')
            sb.append(escapeCsvField(row.nomor)).append(',')
            sb.appendLine(escapeCsvField(row.fotoKendaraan))
        }
        return sb.toString()
    }

    private fun escapeCsvField(value: String): String {
        val trimmed = value.trim()
        val needsQuotes = trimmed.contains(',') ||
            trimmed.contains('"') ||
            trimmed.contains('\n') ||
            trimmed.contains('\r')
        return if (needsQuotes) {
            "\"${trimmed.replace("\"", "\"\"")}\""
        } else {
            trimmed
        }
    }
}
