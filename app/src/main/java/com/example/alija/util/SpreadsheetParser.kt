package com.example.alija.util

import jxl.Workbook
import jxl.WorkbookSettings
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

data class ParsedSpreadsheet(
    val formattedText: String,
    val sheetCount: Int,
    val totalRows: Int,
    val sheetNames: List<String>
)

private const val MAX_ROWS_PER_SHEET = 200
private const val MAX_COLS_PER_SHEET = 30
private const val MAX_OUTPUT_CHARS = 28_000
private const val MAX_CELL_CHARS = 160

object SpreadsheetParser {

    fun isSpreadsheetFile(fileName: String, mimeType: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in setOf("xlsx", "xls", "csv", "tsv")) return true
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        return mime.contains("spreadsheetml") ||
            mime.contains("ms-excel") ||
            mime == "text/csv" ||
            mime == "application/csv" ||
            mime == "text/tab-separated-values"
    }

    fun parse(bytes: ByteArray, fileName: String, mimeType: String?): Result<ParsedSpreadsheet> {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        return try {
            val result = when {
                ext == "xlsx" || mime.contains("spreadsheetml") -> parseXlsx(bytes, fileName)
                ext == "xls" || mime.contains("ms-excel") -> {
                    // Some Android file providers label .xlsx as ms-excel; sniff ZIP header (PK\x03\x04).
                    if (isZipHeader(bytes)) parseXlsx(bytes, fileName)
                    else parseXls(bytes, fileName)
                }
                ext == "tsv" || mime == "text/tab-separated-values" ->
                    parseDelimited(bytes.toString(Charsets.UTF_8), '\t', fileName)
                else ->
                    parseDelimited(bytes.toString(Charsets.UTF_8), ',', fileName)
            }
            Result.success(result)
        } catch (e: Exception) {
            val message = when {
                e.message?.contains("Password", ignoreCase = true) == true ->
                    "This Excel file appears to be password-protected. Please remove the password and try again."
                else ->
                    e.message?.takeIf { it.isNotBlank() }
                        ?: "Could not read spreadsheet. Make sure it is a valid .xlsx, .xls, or .csv file."
            }
            Result.failure(IllegalArgumentException(message, e))
        }
    }

    private fun isZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    private fun parseXls(bytes: ByteArray, fileName: String): ParsedSpreadsheet {
        val settings = WorkbookSettings().apply {
            encoding = "UTF-8"
            setSuppressWarnings(true)
        }
        val workbook = Workbook.getWorkbook(ByteArrayInputStream(bytes), settings)
        try {
            val sheetNames = mutableListOf<String>()
            val sheets = mutableListOf<Pair<String, List<List<String>>>>()
            var totalRows = 0

            for (sheet in workbook.sheets) {
                val name = sheet.name.ifBlank { "Sheet" }
                sheetNames.add(name)
                val rowCount = sheet.rows
                val colCount = sheet.columns.coerceAtMost(MAX_COLS_PER_SHEET)
                totalRows += rowCount

                val rows = mutableListOf<List<String>>()
                val limit = rowCount.coerceAtMost(MAX_ROWS_PER_SHEET)
                for (r in 0 until limit) {
                    val rowCells = ArrayList<String>(colCount)
                    var anyNonEmpty = false
                    for (c in 0 until colCount) {
                        val value = sheet.getCell(c, r).contents.orEmpty()
                            .replace(Regex("[\\r\\n]+"), " ")
                            .trim()
                            .take(MAX_CELL_CHARS)
                        if (value.isNotEmpty()) anyNonEmpty = true
                        rowCells.add(value)
                    }
                    if (anyNonEmpty || r == 0) {
                        rows.add(rowCells)
                    }
                }
                sheets.add(name to rows)
            }

            return formatWorkbook(fileName, sheetNames, sheets, totalRows)
        } finally {
            try {
                workbook.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseXlsx(bytes: ByteArray, fileName: String): ParsedSpreadsheet {
        val zipEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.trimStart('/')
                if (
                    !entry.isDirectory && (
                        name == "xl/sharedStrings.xml" ||
                            name == "xl/workbook.xml" ||
                            name == "xl/_rels/workbook.xml.rels" ||
                            name == "xl/styles.xml" ||
                            (name.startsWith("xl/worksheets/") && name.endsWith(".xml"))
                        )
                ) {
                    zipEntries[name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val sharedStrings = zipEntries["xl/sharedStrings.xml"]
            ?.let { parseSharedStrings(it.toString(Charsets.UTF_8)) }
            ?: emptyList()

        val dateStyleIndices = zipEntries["xl/styles.xml"]
            ?.let { parseDateStyleIndices(it.toString(Charsets.UTF_8)) }
            ?: emptySet()

        val relsMap = zipEntries["xl/_rels/workbook.xml.rels"]
            ?.let { parseWorkbookRels(it.toString(Charsets.UTF_8)) }
            ?: emptyMap()

        val sheetTargets = zipEntries["xl/workbook.xml"]
            ?.let { parseWorkbookSheets(it.toString(Charsets.UTF_8), relsMap) }
            ?.filter { zipEntries.containsKey(it.second) }
            .orEmpty()
            .ifEmpty {
                zipEntries.keys
                    .filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
                    .sorted()
                    .mapIndexed { idx, path -> "Sheet${idx + 1}" to path }
            }

        if (sheetTargets.isEmpty()) {
            throw IllegalArgumentException("No readable worksheets found in $fileName.")
        }

        val sheetNames = mutableListOf<String>()
        val sheets = mutableListOf<Pair<String, List<List<String>>>>()
        var totalRows = 0

        for ((sheetName, path) in sheetTargets) {
            val xmlBytes = zipEntries[path] ?: continue
            val (rows, rawRowCount) = parseWorksheetXml(
                xml = xmlBytes.toString(Charsets.UTF_8),
                sharedStrings = sharedStrings,
                dateStyleIndices = dateStyleIndices
            )
            sheetNames.add(sheetName)
            totalRows += rawRowCount
            sheets.add(sheetName to rows)
        }

        return formatWorkbook(fileName, sheetNames, sheets, totalRows)
    }

    private fun parseSharedStrings(xml: String): List<String> {
        val list = mutableListOf<String>()
        val parser = newPullParser(xml)
        var inSi = false
        var inT = false
        var inPhonetic = false
        val current = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> {
                        inSi = true
                        current.clear()
                    }
                    "rPh" -> inPhonetic = true
                    "t" -> if (inSi && !inPhonetic) inT = true
                }
                XmlPullParser.TEXT -> if (inSi && inT && !inPhonetic) {
                    current.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "rPh" -> inPhonetic = false
                    "si" -> {
                        list.add(current.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun parseDateStyleIndices(xml: String): Set<Int> {
        val builtInDateFmtIds = setOf(
            14, 15, 16, 17, 18, 19, 20, 21, 22,
            27, 28, 29, 30, 31, 32, 33, 34, 35, 36,
            45, 46, 47, 50, 51, 52, 53, 54, 55, 56, 57, 58
        )
        val customDateFmtIds = mutableSetOf<Int>()
        val dateStyleIndices = mutableSetOf<Int>()

        val parser = newPullParser(xml)
        var inCellXfs = false
        var xfIndex = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "numFmt" -> {
                        val id = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                        val code = parser.getAttributeValue(null, "formatCode").orEmpty()
                        if (id != null && looksLikeDateFormat(code)) {
                            customDateFmtIds.add(id)
                        }
                    }
                    "cellXfs" -> {
                        inCellXfs = true
                        xfIndex = 0
                    }
                    "xf" -> if (inCellXfs) {
                        val numFmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                        if (numFmtId != null && (numFmtId in builtInDateFmtIds || numFmtId in customDateFmtIds)) {
                            dateStyleIndices.add(xfIndex)
                        }
                        xfIndex++
                    }
                }
                XmlPullParser.END_TAG -> if (parser.name == "cellXfs") {
                    inCellXfs = false
                }
            }
            event = parser.next()
        }
        return dateStyleIndices
    }

    private fun looksLikeDateFormat(formatCode: String): Boolean {
        val cleaned = formatCode
            .replace(Regex("\"[^\"]*\""), "")
            .replace(Regex("\\[[^\\]]*]"), "")
            .lowercase(Locale.ROOT)
        return cleaned.contains('y') || cleaned.contains('d') ||
            (cleaned.contains('m') && !cleaned.contains("0.0"))
    }

    private fun parseWorkbookRels(xml: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val parser = newPullParser(xml)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                    val normalized = when {
                        target.startsWith("/xl/") -> target.trimStart('/')
                        target.startsWith("xl/") -> target
                        else -> "xl/${target.trimStart('/')}"
                    }
                    map[id] = normalized
                }
            }
            event = parser.next()
        }
        return map
    }

    private fun parseWorkbookSheets(
        xml: String,
        relsMap: Map<String, String>
    ): List<Pair<String, String>> {
        val sheets = mutableListOf<Pair<String, String>>()
        val parser = newPullParser(xml)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val name = parser.getAttributeValue(null, "name")?.ifBlank { null } ?: "Sheet${sheets.size + 1}"
                val rid = parser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    ?: parser.getAttributeValue(null, "r:id")
                val path = rid?.let { relsMap[it] }
                if (path != null) {
                    sheets.add(name to path)
                }
            }
            event = parser.next()
        }
        return sheets
    }

    private fun parseWorksheetXml(
        xml: String,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): Pair<List<List<String>>, Int> {
        val parser = newPullParser(xml)
        val rows = mutableListOf<List<String>>()
        var rawRowCount = 0

        var inRow = false
        var currentRow = mutableMapOf<Int, String>()
        var maxColInSheet = 0

        var inCell = false
        var cellColIndex = 0
        var cellType = ""
        var cellStyleIndex = -1
        var inV = false
        var inInlineT = false
        val valueBuffer = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        inRow = true
                        rawRowCount++
                        currentRow = mutableMapOf()
                        cellColIndex = 0
                    }
                    "c" -> if (inRow && rows.size < MAX_ROWS_PER_SHEET) {
                        inCell = true
                        val ref = parser.getAttributeValue(null, "r")
                        cellColIndex = if (ref != null) parseColumnIndex(ref) else cellColIndex
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        cellStyleIndex = parser.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                        valueBuffer.clear()
                    }
                    "v" -> if (inCell) inV = true
                    "t" -> if (inCell && cellType == "inlineStr") inInlineT = true
                }
                XmlPullParser.TEXT -> if (inV || inInlineT) {
                    valueBuffer.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> inV = false
                    "t" -> inInlineT = false
                    "c" -> if (inCell) {
                        val rawVal = valueBuffer.toString()
                        val displayVal = when (cellType) {
                            "s" -> rawVal.toIntOrNull()?.let { idx -> sharedStrings.getOrNull(idx) }.orEmpty()
                            "b" -> if (rawVal == "1") "TRUE" else "FALSE"
                            "inlineStr", "str", "e" -> rawVal
                            else -> formatNumericOrDate(rawVal, cellStyleIndex in dateStyleIndices)
                        }
                            .replace(Regex("[\\r\\n]+"), " ")
                            .trim()
                            .take(MAX_CELL_CHARS)

                        if (cellColIndex < MAX_COLS_PER_SHEET) {
                            currentRow[cellColIndex] = displayVal
                            if (cellColIndex + 1 > maxColInSheet) {
                                maxColInSheet = cellColIndex + 1
                            }
                        }
                        cellColIndex++
                        inCell = false
                    }
                    "row" -> if (inRow) {
                        if (rows.size < MAX_ROWS_PER_SHEET && currentRow.values.any { it.isNotEmpty() }) {
                            val rowMaxCol = (currentRow.keys.maxOrNull() ?: 0) + 1
                            val rowList = (0 until rowMaxCol).map { col -> currentRow[col].orEmpty() }
                            rows.add(rowList)
                        }
                        inRow = false
                    }
                }
            }
            event = parser.next()
        }

        val normalizedColCount = maxColInSheet.coerceAtMost(MAX_COLS_PER_SHEET)
        val normalizedRows = rows.map { row ->
            if (row.size >= normalizedColCount) row.take(normalizedColCount)
            else row + List(normalizedColCount - row.size) { "" }
        }
        return normalizedRows to rawRowCount
    }

    private fun parseColumnIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun formatNumericOrDate(raw: String, isDateStyle: Boolean): String {
        if (raw.isBlank()) return ""
        val num = raw.toDoubleOrNull() ?: return raw
        if (isDateStyle && num in 1.0..100000.0) {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.clear()
            // Excel 1900 epoch (accounts for Excel's historic 1900 leap-year bug)
            cal.set(1899, Calendar.DECEMBER, 30)
            val wholeDays = num.toInt()
            cal.add(Calendar.DAY_OF_YEAR, wholeDays)
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return sdf.format(cal.time)
        }
        return if (num % 1.0 == 0.0 && kotlin.math.abs(num) < 1e12) {
            num.toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", num).trimEnd('0').trimEnd('.')
        }
    }

    private fun parseDelimited(content: String, delimiter: Char, fileName: String): ParsedSpreadsheet {
        val lines = content.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val rows = mutableListOf<List<String>>()
        var nonEmptyTotal = 0

        for (line in lines) {
            if (line.isBlank()) continue
            nonEmptyTotal++
            if (rows.size < MAX_ROWS_PER_SHEET) {
                rows.add(splitCsvLine(line, delimiter).take(MAX_COLS_PER_SHEET))
            }
        }

        val maxCols = rows.maxOfOrNull { it.size } ?: 0
        val normalized = rows.map { r ->
            if (r.size >= maxCols) r else r + List(maxCols - r.size) { "" }
        }
        val sheetName = fileName.substringBeforeLast('.')
        return formatWorkbook(fileName, listOf(sheetName), listOf(sheetName to normalized), nonEmptyTotal)
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    cells.add(current.toString().trim().take(MAX_CELL_CHARS))
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        cells.add(current.toString().trim().take(MAX_CELL_CHARS))
        return cells
    }

    private fun formatWorkbook(
        fileName: String,
        sheetNames: List<String>,
        sheets: List<Pair<String, List<List<String>>>>,
        totalRows: Int
    ): ParsedSpreadsheet {
        val sb = StringBuilder()
        sb.append("Spreadsheet file: ").append(fileName).append("\n")
        sb.append("Sheets (").append(sheetNames.size).append("): ")
            .append(sheetNames.joinToString(", ")).append("\n")
        sb.append("Total rows: ").append(totalRows).append("\n\n")

        var truncated = false
        for ((name, rows) in sheets) {
            if (sb.length >= MAX_OUTPUT_CHARS) {
                truncated = true
                break
            }
            sb.append("## Sheet: ").append(name).append("\n")
            if (rows.isEmpty()) {
                sb.append("(Empty sheet)\n\n")
                continue
            }
            val header = rows.first()
            sb.append("| ")
                .append(header.joinToString(" | ") { sanitizePipe(it.ifBlank { "Col" }) })
                .append(" |\n")
            sb.append("| ")
                .append(header.joinToString(" | ") { "---" })
                .append(" |\n")

            for (rowIdx in 1 until rows.size) {
                val line = "| " + rows[rowIdx].joinToString(" | ") { sanitizePipe(it) } + " |\n"
                if (sb.length + line.length > MAX_OUTPUT_CHARS) {
                    truncated = true
                    break
                }
                sb.append(line)
            }
            sb.append("\n")
        }

        if (totalRows > MAX_ROWS_PER_SHEET * sheets.size || truncated) {
            sb.append("[Note: Large spreadsheet was truncated to fit context. Analyze the shown rows honestly and mention this limit.]\n")
        }

        return ParsedSpreadsheet(
            formattedText = sb.toString().trim(),
            sheetCount = sheetNames.size,
            totalRows = totalRows,
            sheetNames = sheetNames
        )
    }

    private fun sanitizePipe(text: String): String = text.replace("|", "/")

    private fun newPullParser(xml: String): XmlPullParser =
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            .newPullParser().apply { setInput(StringReader(xml)) }
}
