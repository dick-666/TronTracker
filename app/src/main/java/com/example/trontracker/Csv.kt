package com.example.trontracker

/** Минимальный CSV: экспорт в UTF-8 с BOM (чтобы Excel видел кириллицу), импорт с авто-определением , или ; */
object Csv {
    private const val BOM = "﻿"

    fun write(wallets: List<Wallet>): String {
        val sb = StringBuilder(BOM)
        sb.append("address,comment\r\n")
        for (w in wallets) {
            sb.append(escape(w.address)).append(',').append(escape(w.comment)).append("\r\n")
        }
        return sb.toString()
    }

    private fun escape(s: String): String {
        val needsQuotes = s.any { it == ',' || it == ';' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun parse(text: String): List<List<String>> {
        val src = text.removePrefix(BOM)
        val firstLine = src.lineSequence().firstOrNull().orEmpty()
        val delimiter = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','

        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < src.length && src[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else if (c == '"') {
                inQuotes = true
            } else if (c == delimiter) {
                row.add(field.toString())
                field.setLength(0)
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < src.length && src[i + 1] == '\n') i++
                row.add(field.toString())
                field.setLength(0)
                rows.add(row)
                row = mutableListOf()
            } else {
                field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows.filter { r -> r.any { it.isNotBlank() } }
    }
}
