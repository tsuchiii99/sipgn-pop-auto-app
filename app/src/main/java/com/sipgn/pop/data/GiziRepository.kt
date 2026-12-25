package com.sipgn.pop.data

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

// =====================================================================
// DATA MODEL
// =====================================================================
data class GiziData(
    val dateLabel: String,
    val porsiBesar: List<Double>,
    val porsiKecil: List<Double>
)

class MissingSheetUrlException(message: String) : Exception(message)

// =====================================================================
// REPOSITORY – Fetch & Parse Gizi dari:
// 1. Google Sheets (CSV online, multi-tab)
// 2. File Excel / CSV lokal (.xls, .xlsx, .csv — bisa offline)
// =====================================================================
object GiziRepository {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val MONTH_NAMES_INDO = arrayOf(
        "Januari", "Februari", "Maret", "April", "Mei", "Juni",
        "Juli", "Agustus", "September", "Oktober", "November", "Desember"
    )
    private val DAY_NAMES_INDO = arrayOf(
        "Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu"
    )

    // ----------------------------------------------------------------
    // Tes koneksi link Google Sheets dari menu pengaturan
    // ----------------------------------------------------------------
    suspend fun testSheetConnection(rawUrl: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val target = MasterData.parseSheetTarget(rawUrl)
                    ?: return@withContext Result.failure(
                        Exception("Format link tidak valid. Tempel link Google Sheets yang lengkap.")
                    )

                if (target.spreadsheetId != null) {
                    val tabs = discoverSheetTabs(target.spreadsheetId)
                    val csvCheckUrl = MasterData.buildSpreadsheetCsvUrl(target.spreadsheetId, target.preferredGid)
                    val csvText = downloadCsv(csvCheckUrl)
                    if (looksLikeLoginOrHtml(csvText)) {
                        return@withContext Result.failure(
                            Exception("Sheets masih privat / tidak bisa diakses. Pastikan akses berbagi diubah ke 'Siapa saja yang memiliki link (Pelihat)'.")
                        )
                    }
                    val rowCount = csvText.lineSequence().count { it.isNotBlank() }
                    val tabInfo = if (tabs.isNotEmpty()) {
                        "Tab terdeteksi (${tabs.size}): ${tabs.take(6).joinToString(", ") { it.first }}" +
                            if (tabs.size > 6) ", ..." else ""
                    } else {
                        "Tab default terbaca ($rowCount baris)"
                    }
                    Result.success("✅ Terhubung ke Google Sheets!\n$tabInfo")
                } else if (target.directCsvUrl != null) {
                    val csvText = downloadCsv(target.directCsvUrl)
                    if (looksLikeLoginOrHtml(csvText)) {
                        return@withContext Result.failure(
                            Exception("URL tidak mengembalikan CSV. Pastikan memakai link Google Sheets atau link 'Publish to web (CSV)'.")
                        )
                    }
                    val rowCount = csvText.lineSequence().count { it.isNotBlank() }
                    Result.success("✅ Link CSV terbaca ($rowCount baris).")
                } else {
                    Result.failure(Exception("Link Google Sheets tidak dikenali."))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // ----------------------------------------------------------------
    // Tes baca file Excel / CSV lokal (.xls, .xlsx, .csv)
    // ----------------------------------------------------------------
    suspend fun testLocalGiziFile(file: File, displayName: String = file.name): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val sheets = readLocalSpreadsheet(file, displayName)
                if (sheets.isEmpty()) {
                    return@withContext Result.failure(Exception("File tidak memiliki sheet/baris data yang bisa dibaca."))
                }
                val totalRows = sheets.sumOf { it.second.size }
                val names = sheets.take(6).joinToString(", ") { it.first }
                val suffix = if (sheets.size > 6) ", ..." else ""
                Result.success("✅ File \"$displayName\" valid!\nSheet (${sheets.size}): $names$suffix ($totalRows baris)")
            } catch (e: Exception) {
                Result.failure(Exception("Gagal membaca file Excel/CSV: ${e.message}"))
            }
        }

    // ----------------------------------------------------------------
    // Entry point utama: pilih sumber aktif (File Excel lokal / Google Sheets)
    // ----------------------------------------------------------------
    suspend fun fetchGiziForDateFromConfig(
        targetDate: Date,
        sheetUrl: String,
        localFilePath: String,
        localFileName: String,
        sourceMode: String
    ): Result<GiziData> {
        val localFile = localFilePath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
        val useLocal = when {
            sourceMode == MasterData.GIZI_SOURCE_LOCAL && localFile != null -> true
            sourceMode == MasterData.GIZI_SOURCE_SHEET && sheetUrl.isNotBlank() -> false
            localFile != null -> true
            else -> false
        }

        return if (useLocal && localFile != null) {
            fetchGiziFromLocalFile(targetDate, localFile, localFileName.ifBlank { localFile.name })
        } else {
            fetchGiziForExactDate(targetDate, sheetUrl)
        }
    }

    // ----------------------------------------------------------------
    // Ambil data gizi dari file lokal (.xls, .xlsx, .csv)
    // ----------------------------------------------------------------
    suspend fun fetchGiziFromLocalFile(
        targetDate: Date,
        file: File,
        displayName: String = file.name
    ): Result<GiziData> = withContext(Dispatchers.IO) {
        try {
            if (!file.exists()) {
                return@withContext Result.failure(
                    MissingSheetUrlException("File Excel Gizi lokal tidak ditemukan. Silakan pilih ulang di menu Pengaturan Gizi.")
                )
            }

            val (searchTerms, displayLabel, monthName, year) = buildDateSearchParams(targetDate)
            val sheets = readLocalSpreadsheet(file, displayName)
            if (sheets.isEmpty()) {
                return@withContext Result.failure(Exception("File \"$displayName\" kosong atau tidak terbaca."))
            }

            val prioritized = sheets.sortedByDescending { (name, _) ->
                val lower = name.lowercase()
                var score = 0
                if (lower.contains(monthName.lowercase())) score += 10
                if (lower.contains(year.toString())) score += 5
                score
            }

            for ((_, rows) in prioritized) {
                val parsed = parseGiziFromRows(rows, searchTerms, displayLabel)
                if (parsed != null) return@withContext Result.success(parsed)
            }

            Result.failure(Exception("Data gizi untuk ($displayLabel) tidak ditemukan di file \"$displayName\""))
        } catch (e: Exception) {
            Result.failure(Exception("Gagal membaca file \"$displayName\": ${e.message}"))
        }
    }

    // ----------------------------------------------------------------
    // Ambil data gizi berdasarkan link Google Sheets milik SPPG
    // ----------------------------------------------------------------
    suspend fun fetchGiziForExactDate(targetDate: Date, rawSheetUrl: String): Result<GiziData> =
        withContext(Dispatchers.IO) {
            try {
                if (rawSheetUrl.isBlank()) {
                    return@withContext Result.failure(
                        MissingSheetUrlException("Sumber data Gizi belum diatur. Isi link Google Sheets atau pilih file Excel (.xls/.xlsx) di menu utama app.")
                    )
                }

                val target = MasterData.parseSheetTarget(rawSheetUrl)
                    ?: return@withContext Result.failure(
                        MissingSheetUrlException("Format link Google Sheets tidak valid. Periksa kembali link Sheets Anda.")
                    )

                val (searchTerms, displayLabel, monthName, year) = buildDateSearchParams(targetDate)

                var lastError: Exception? = null
                var downloadedAnyValidCsv = false

                if (target.spreadsheetId != null) {
                    val sheetId = target.spreadsheetId
                    val checkedGids = LinkedHashSet<String>()

                    // 1. Jika user menempelkan link dengan gid tertentu, coba dulu
                    if (!target.preferredGid.isNullOrBlank()) {
                        checkedGids.add(target.preferredGid)
                        try {
                            val csvText = downloadCsv(MasterData.buildSpreadsheetCsvUrl(sheetId, target.preferredGid))
                            if (!looksLikeLoginOrHtml(csvText)) {
                                downloadedAnyValidCsv = true
                                val parsed = parseGiziFromCsv(csvText, searchTerms, displayLabel)
                                if (parsed != null) return@withContext Result.success(parsed)
                            }
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }

                    // 2. Scan semua tab di spreadsheet (prioritaskan nama bulan / tahun target)
                    val discoveredTabs = discoverSheetTabs(sheetId)
                    val prioritizedTabs = discoveredTabs.sortedByDescending { (name, _) ->
                        val lower = name.lowercase()
                        var score = 0
                        if (lower.contains(monthName.lowercase())) score += 10
                        if (lower.contains(year.toString())) score += 5
                        score
                    }

                    for ((_, gid) in prioritizedTabs) {
                        if (!checkedGids.add(gid)) continue
                        try {
                            val csvText = downloadCsv(MasterData.buildSpreadsheetCsvUrl(sheetId, gid))
                            if (looksLikeLoginOrHtml(csvText)) continue
                            downloadedAnyValidCsv = true
                            val parsed = parseGiziFromCsv(csvText, searchTerms, displayLabel)
                            if (parsed != null) return@withContext Result.success(parsed)
                        } catch (e: Exception) {
                            lastError = e
                        }
                    }

                    // 3. Fallback ke sheet pertama (tanpa gid) jika belum terdownload
                    if (!downloadedAnyValidCsv) {
                        val fallbackUrls = listOf(
                            MasterData.buildSpreadsheetCsvUrl(sheetId, target.preferredGid),
                            MasterData.buildSpreadsheetExportCsvUrl(sheetId, target.preferredGid)
                        )
                        for (url in fallbackUrls) {
                            try {
                                val csvText = downloadCsv(url)
                                if (looksLikeLoginOrHtml(csvText)) {
                                    lastError = Exception(
                                        "Google Sheets masih privat. Ubah akses ke 'Siapa saja yang memiliki link (Pelihat)'."
                                    )
                                    continue
                                }
                                downloadedAnyValidCsv = true
                                val parsed = parseGiziFromCsv(csvText, searchTerms, displayLabel)
                                if (parsed != null) return@withContext Result.success(parsed)
                            } catch (e: Exception) {
                                lastError = e
                            }
                        }
                    }
                } else if (target.directCsvUrl != null) {
                    val csvText = downloadCsv(target.directCsvUrl)
                    if (looksLikeLoginOrHtml(csvText)) {
                        return@withContext Result.failure(
                            Exception("Link tidak mengembalikan CSV publik. Pastikan akses Sheets dibuka untuk umum.")
                        )
                    }
                    downloadedAnyValidCsv = true
                    val parsed = parseGiziFromCsv(csvText, searchTerms, displayLabel)
                    if (parsed != null) return@withContext Result.success(parsed)
                }

                if (!downloadedAnyValidCsv && lastError != null) {
                    return@withContext Result.failure(lastError)
                }

                Result.failure(Exception("Data gizi untuk ($displayLabel) tidak ditemukan di Google Sheets"))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private data class DateSearchParams(
        val searchTerms: List<String>,
        val displayLabel: String,
        val monthName: String,
        val year: Int
    )

    private fun buildDateSearchParams(targetDate: Date): DateSearchParams {
        val cal = Calendar.getInstance().apply { time = targetDate }
        val dateNum = cal.get(Calendar.DAY_OF_MONTH)
        val monthNum = cal.get(Calendar.MONTH) + 1
        val year = cal.get(Calendar.YEAR)
        val dayName = DAY_NAMES_INDO[cal.get(Calendar.DAY_OF_WEEK) - 1]
        val monthName = MONTH_NAMES_INDO[cal.get(Calendar.MONTH)]

        val datePadded = dateNum.toString().padStart(2, '0')
        val monthPadded = monthNum.toString().padStart(2, '0')
        val displayLabel = "$dayName, $dateNum $monthName $year"

        val searchTerms = listOf(
            "$dayName, $datePadded $monthName $year".uppercase(),
            "$dayName, $dateNum $monthName $year".uppercase(),
            "$dayName $datePadded $monthName $year".uppercase(),
            "$dayName $dateNum $monthName $year".uppercase(),
            "$datePadded $monthName $year".uppercase(),
            "$dateNum $monthName $year".uppercase(),
            "$dateNum/$monthNum/$year",
            "$datePadded/$monthPadded/$year",
            "$year-$monthPadded-$datePadded"
        )
        return DateSearchParams(searchTerms, displayLabel, monthName, year)
    }

    // ----------------------------------------------------------------
    // Reader File Lokal (.xls, .xlsx, .csv)
    // ----------------------------------------------------------------
    private fun readLocalSpreadsheet(file: File, displayName: String): List<Pair<String, List<List<String>>>> {
        val lower = displayName.lowercase(Locale.US)
        val extFromFile = file.name.lowercase(Locale.US)
        return when {
            lower.endsWith(".xls") || extFromFile.endsWith(".xls") -> readXlsWorkbook(file)
            lower.endsWith(".xlsx") || extFromFile.endsWith(".xlsx") -> readXlsxWorkbook(file)
            lower.endsWith(".csv") || extFromFile.endsWith(".csv") -> {
                val text = file.readText(Charsets.UTF_8)
                listOf("CSV" to parseCsvToRows(text))
            }
            else -> {
                // Deteksi magic bytes: ZIP ("PK") = .xlsx, OLE2 (D0 CF 11 E0) = .xls
                val header = ByteArray(4)
                val read = runCatching { FileInputStream(file).use { it.read(header) } }.getOrDefault(0)
                when {
                    read >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() -> readXlsxWorkbook(file)
                    read >= 4 && header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() -> readXlsWorkbook(file)
                    else -> listOf("CSV" to parseCsvToRows(file.readText(Charsets.UTF_8)))
                }
            }
        }
    }

    private fun readXlsWorkbook(file: File): List<Pair<String, List<List<String>>>> {
        val sheets = mutableListOf<Pair<String, List<List<String>>>>()
        FileInputStream(file).use { fis ->
            HSSFWorkbook(fis).use { wb ->
                val evaluator = wb.creationHelper.createFormulaEvaluator()
                val formatter = DataFormatter(Locale.US)
                for (s in 0 until wb.numberOfSheets) {
                    val sheet = wb.getSheetAt(s) ?: continue
                    val rows = mutableListOf<List<String>>()
                    for (r in 0..sheet.lastRowNum) {
                        val row = sheet.getRow(r) ?: continue
                        val lastCol = row.lastCellNum.toInt()
                        if (lastCol <= 0) continue
                        val cells = MutableList(lastCol) { "" }
                        for (c in 0 until lastCol) {
                            val cell = row.getCell(c) ?: continue
                            cells[c] = try {
                                val effectiveType = if (cell.cellType == CellType.FORMULA) {
                                    evaluator.evaluateFormulaCell(cell)
                                } else {
                                    cell.cellType
                                }
                                when (effectiveType) {
                                    CellType.NUMERIC -> {
                                        if (DateUtil.isCellDateFormatted(cell)) {
                                            formatDateIndo(cell.dateCellValue)
                                        } else {
                                            val v = cell.numericCellValue
                                            if (v.isNaN() || v.isInfinite()) "" else v.toString()
                                        }
                                    }
                                    CellType.STRING -> cell.stringCellValue.trim()
                                    CellType.BOOLEAN -> cell.booleanCellValue.toString()
                                    else -> formatter.formatCellValue(cell, evaluator).trim()
                                }
                            } catch (_: Exception) {
                                runCatching { formatter.formatCellValue(cell).trim() }.getOrDefault("")
                            }
                        }
                        rows.add(cells)
                    }
                    sheets.add(sheet.sheetName.orEmpty().ifBlank { "Sheet${s + 1}" } to rows)
                }
            }
        }
        return sheets
    }

    private fun readXlsxWorkbook(file: File): List<Pair<String, List<List<String>>>> {
        val result = mutableListOf<Pair<String, List<List<String>>>>()
        ZipFile(file).use { zip ->
            val sharedStrings = readXlsxSharedStrings(zip)
            val dateStyleIndices = readXlsxDateStyleIndices(zip)
            val rels = readXlsxWorkbookRels(zip)
            val sheetEntries = readXlsxSheetList(zip, rels)

            if (sheetEntries.isEmpty()) {
                // Fallback scan xl/worksheets/sheet*.xml
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.name.startsWith("xl/worksheets/sheet") && e.name.endsWith(".xml")) {
                        val rows = readXlsxSheetRows(zip, e.name, sharedStrings, dateStyleIndices)
                        result.add(e.name.substringAfterLast('/').removeSuffix(".xml") to rows)
                    }
                }
            } else {
                for ((name, path) in sheetEntries) {
                    val rows = readXlsxSheetRows(zip, path, sharedStrings, dateStyleIndices)
                    result.add(name to rows)
                }
            }
        }
        return result
    }

    private fun readXlsxSharedStrings(zip: ZipFile): List<String> {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyList()
        val list = mutableListOf<String>()
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var inSi = false
            var inText = false
            val sb = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "si" -> {
                                inSi = true
                                sb.setLength(0)
                            }
                            "t" -> if (inSi) inText = true
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inSi && inText) sb.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "t" -> inText = false
                            "si" -> {
                                list.add(sb.toString().trim())
                                inSi = false
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return list
    }

    private fun readXlsxDateStyleIndices(zip: ZipFile): Set<Int> {
        val entry = zip.getEntry("xl/styles.xml") ?: return emptySet()
        val customDateFmtIds = mutableSetOf<Int>()
        val builtInDateFmtIds = setOf(14, 15, 16, 17, 18, 19, 20, 21, 22, 27, 30, 36, 45, 46, 47, 50, 57)
        val dateStyleIndices = mutableSetOf<Int>()

        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var inCellXfs = false
            var xfIndex = 0
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "numFmt" -> {
                                val id = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                                val code = parser.getAttributeValue(null, "formatCode").orEmpty()
                                    .replace(Regex("\\[[^\\]]*]"), "")
                                    .replace(Regex("\"[^\"]*\""), "")
                                    .lowercase(Locale.US)
                                if (id != null && (code.contains('y') || (code.contains('d') && code.contains('m')))) {
                                    customDateFmtIds.add(id)
                                }
                            }
                            "cellXfs" -> {
                                inCellXfs = true
                                xfIndex = 0
                            }
                            "xf" -> if (inCellXfs) {
                                val fmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                                if (fmtId != null && (fmtId in builtInDateFmtIds || fmtId in customDateFmtIds)) {
                                    dateStyleIndices.add(xfIndex)
                                }
                                xfIndex++
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "cellXfs") inCellXfs = false
                    }
                }
                event = parser.next()
            }
        }
        return dateStyleIndices
    }

    private fun readXlsxWorkbookRels(zip: ZipFile): Map<String, String> {
        val entry = zip.getEntry("xl/_rels/workbook.xml.rels") ?: return emptyMap()
        val rels = mutableMapOf<String, String>()
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")
                    if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                        val normalized = when {
                            target.startsWith("/xl/") -> target.removePrefix("/")
                            target.startsWith("/") -> target.removePrefix("/")
                            target.startsWith("xl/") -> target
                            else -> "xl/$target"
                        }
                        rels[id] = normalized
                    }
                }
                event = parser.next()
            }
        }
        return rels
    }

    private fun readXlsxSheetList(zip: ZipFile, rels: Map<String, String>): List<Pair<String, String>> {
        val entry = zip.getEntry("xl/workbook.xml") ?: return emptyList()
        val sheets = mutableListOf<Pair<String, String>>()
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                    val name = parser.getAttributeValue(null, "name").orEmpty().ifBlank { "Sheet${sheets.size + 1}" }
                    var rid = parser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    if (rid.isNullOrBlank()) rid = parser.getAttributeValue(null, "r:id")
                    val path = rid?.let { rels[it] }
                    if (!path.isNullOrBlank() && zip.getEntry(path) != null) {
                        sheets.add(name to path)
                    }
                }
                event = parser.next()
            }
        }
        return sheets
    }

    private fun readXlsxSheetRows(
        zip: ZipFile,
        entryPath: String,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): List<List<String>> {
        val entry = zip.getEntry(entryPath) ?: return emptyList()
        val rows = mutableListOf<List<String>>()
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, "UTF-8")
            var event = parser.eventType
            var currentRow = mutableMapOf<Int, String>()
            var maxCol = -1
            var inCell = false
            var inValue = false
            var inInlineText = false
            var cellCol = -1
            var cellType = ""
            var cellStyle = -1
            val valSb = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "row" -> {
                                currentRow = mutableMapOf()
                                maxCol = -1
                            }
                            "c" -> {
                                inCell = true
                                cellType = parser.getAttributeValue(null, "t").orEmpty()
                                cellStyle = parser.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                                val ref = parser.getAttributeValue(null, "r").orEmpty()
                                cellCol = columnRefToIndex(ref).let { if (it >= 0) it else maxCol + 1 }
                                valSb.setLength(0)
                            }
                            "v" -> if (inCell) inValue = true
                            "t" -> if (inCell && cellType == "inlineStr") inInlineText = true
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inCell && (inValue || inInlineText)) {
                            valSb.append(parser.text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "v" -> inValue = false
                            "t" -> inInlineText = false
                            "c" -> {
                                val raw = valSb.toString().trim()
                                val decoded = when (cellType) {
                                    "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                                    "inlineStr", "str" -> raw
                                    "b" -> if (raw == "1") "true" else "false"
                                    else -> {
                                        val num = raw.toDoubleOrNull()
                                        if (num != null && cellStyle in dateStyleIndices) {
                                            excelSerialToDateIndo(num) ?: raw
                                        } else {
                                            raw
                                        }
                                    }
                                }
                                if (cellCol >= 0 && decoded.isNotEmpty()) {
                                    currentRow[cellCol] = decoded
                                    if (cellCol > maxCol) maxCol = cellCol
                                }
                                inCell = false
                            }
                            "row" -> {
                                if (maxCol >= 0) {
                                    val rowList = MutableList(maxCol + 1) { "" }
                                    currentRow.forEach { (idx, v) -> rowList[idx] = v }
                                    rows.add(rowList)
                                }
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return rows
    }

    private fun columnRefToIndex(cellRef: String): Int {
        var idx = 0
        var hasLetters = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                idx = idx * 26 + (ch - 'A' + 1)
                hasLetters = true
            } else if (ch in 'a'..'z') {
                idx = idx * 26 + (ch - 'a' + 1)
                hasLetters = true
            } else {
                break
            }
        }
        return if (hasLetters) idx - 1 else -1
    }

    private fun excelSerialToDateIndo(serial: Double): String? {
        return runCatching {
            val days = serial.toLong()
            if (days < 1 || days > 100000) return null
            // Excel epoch: 1899-12-30
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(1899, Calendar.DECEMBER, 30)
                add(Calendar.DAY_OF_YEAR, days.toInt())
            }
            formatDateIndo(cal.time)
        }.getOrNull()
    }

    private fun formatDateIndo(date: Date?): String {
        if (date == null) return ""
        val cal = Calendar.getInstance().apply { time = date }
        val dayName = DAY_NAMES_INDO[cal.get(Calendar.DAY_OF_WEEK) - 1]
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val m = MONTH_NAMES_INDO[cal.get(Calendar.MONTH)]
        val y = cal.get(Calendar.YEAR)
        val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)
        return "$dayName, $d $m $y ($iso)"
    }

    // ----------------------------------------------------------------
    // Network & Tab Discovery (Google Sheets)
    // ----------------------------------------------------------------
    private fun downloadCsv(url: String): String {
        val request = Request.Builder().url(url).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 401 || response.code == 403) {
                    throw Exception(
                        "Akses Google Sheets ditolak (HTTP ${response.code}). Ubah berbagi ke 'Siapa saja yang memiliki link (Pelihat)'."
                    )
                }
                throw Exception("Gagal mengambil Google Sheets (HTTP ${response.code})")
            }
            response.body?.string() ?: throw Exception("Response kosong dari Google Sheets")
        }
    }

    private fun looksLikeLoginOrHtml(text: String): Boolean {
        val trimmed = text.trimStart()
        return trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
    }

    private fun discoverSheetTabs(spreadsheetId: String): List<Pair<String, String>> {
        return try {
            val request = Request.Builder()
                .url(MasterData.buildSpreadsheetHtmlViewUrl(spreadsheetId))
                .build()
            val html = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                response.body?.string().orEmpty()
            }
            val regex = Regex("""name:\s*"([^"]+)"[^}]*?gid:\s*"?(\d+)"?""")
            regex.findAll(html)
                .map { it.groupValues[1].trim() to it.groupValues[2].trim() }
                .distinctBy { it.second }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ----------------------------------------------------------------
    // Shared Parser (digunakan oleh Google Sheets CSV, .xlsx, .xls, .csv)
    // ----------------------------------------------------------------
    private fun parseCsvToRows(csvText: String): List<List<String>> {
        val clean = csvText.replace("\uFEFF", "")
        val firstNonEmpty = clean.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        val delimiter = if (firstNonEmpty.count { it == ';' } > firstNonEmpty.count { it == ',' }) ';' else ','
        return clean.lineSequence().map { parseCsvLine(it, delimiter) }.toList()
    }

    private fun parseGiziFromCsv(
        csvText: String,
        searchTerms: List<String>,
        displayLabel: String
    ): GiziData? = parseGiziFromRows(parseCsvToRows(csvText), searchTerms, displayLabel)

    private fun parseGiziFromRows(
        lines: List<List<String>>,
        searchTerms: List<String>,
        displayLabel: String
    ): GiziData? {
        var foundPorsiBesar: List<Double>? = null
        var foundPorsiKecil: List<Double>? = null

        outer@ for (term in searchTerms) {
            for (i in lines.indices) {
                val rowText = lines[i]
                    .joinToString(" ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .uppercase()
                if (!rowText.contains(term)) continue

                // Cari baris TOTAL ENERGI / KEBUTUHAN ENERGI dalam 35 baris ke bawah
                for (j in i until minOf(i + 35, lines.size)) {
                    val subRow = lines[j]
                        .joinToString(" ")
                        .replace(Regex("\\s+"), " ")
                        .uppercase()
                    if (!subRow.contains("TOTAL ENERGI") && !subRow.contains("KEBUTUHAN ENERGI")) continue

                    val numbersWithIdx = lines[j].mapIndexedNotNull { idx, cell ->
                        val num = parseNumericCell(cell)
                        if (num != null && num > 0) Pair(idx, num) else null
                    }

                    // Deteksi batas kolom dari posisi label "TOTAL ENERGI" / "KEBUTUHAN ENERGI"
                    val sectionStarts = lines[j].mapIndexedNotNull { idx, cell ->
                        val upper = cell.uppercase()
                        if (upper.contains("TOTAL ENERGI") || upper.contains("KEBUTUHAN ENERGI")) idx else null
                    }

                    val kecilByCol: List<Pair<Int, Double>>
                    val besarByCol: List<Pair<Int, Double>>
                    if (sectionStarts.size >= 2) {
                        val kecilStart = sectionStarts[0]
                        val besarStart = sectionStarts[1]
                        val besarEnd = sectionStarts.getOrElse(2) { Int.MAX_VALUE }
                        kecilByCol = numbersWithIdx.filter { it.first in kecilStart until besarStart }
                        besarByCol = numbersWithIdx.filter { it.first in besarStart until besarEnd }
                    } else {
                        kecilByCol = numbersWithIdx.filter { it.first < 11 }
                        besarByCol = numbersWithIdx.filter { it.first in 11..21 }
                    }

                    if (kecilByCol.size >= 5) {
                        foundPorsiKecil = kecilByCol.take(5).map { it.second }
                    }
                    if (besarByCol.size >= 5) {
                        foundPorsiBesar = besarByCol.take(5).map { it.second }
                    }

                    // Fallback jika kolom digeser
                    if (foundPorsiKecil == null && foundPorsiBesar == null && numbersWithIdx.size >= 10) {
                        foundPorsiKecil = numbersWithIdx.take(5).map { it.second }
                        foundPorsiBesar = numbersWithIdx.drop(5).take(5).map { it.second }
                    } else if (foundPorsiKecil == null && foundPorsiBesar == null && numbersWithIdx.size >= 5) {
                        val kecil = numbersWithIdx.filter { it.first < 14 }
                        val besar = numbersWithIdx.filter { it.first >= 14 }
                        if (kecil.size >= 5) foundPorsiKecil = kecil.take(5).map { it.second }
                        if (besar.size >= 5) foundPorsiBesar = besar.take(5).map { it.second }
                    }

                    if (foundPorsiBesar != null || foundPorsiKecil != null) break
                }
                if (foundPorsiBesar != null || foundPorsiKecil != null) break@outer
            }
        }

        // Fallback jika hanya satu yang ditemukan
        if (foundPorsiBesar == null && foundPorsiKecil != null) foundPorsiBesar = foundPorsiKecil
        if (foundPorsiKecil == null && foundPorsiBesar != null) foundPorsiKecil = foundPorsiBesar

        val finalBesar = foundPorsiBesar
        val finalKecil = foundPorsiKecil
        return if (finalBesar != null && finalKecil != null) {
            GiziData(displayLabel, finalBesar, finalKecil)
        } else {
            null
        }
    }

    private fun parseCsvLine(line: String, delimiter: Char = ','): List<String> {
        val result = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        val cleanLine = line.trimEnd('\r')
        while (i < cleanLine.length) {
            val ch = cleanLine[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < cleanLine.length && cleanLine[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    result.add(sb.toString().trim())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        result.add(sb.toString().trim())
        return result
    }

    private fun parseNumericCell(cell: String): Double? {
        val trimmed = cell.trim()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.contains(',') && !trimmed.contains('.')) {
            trimmed.replace(",", ".")
        } else {
            trimmed
        }
        return normalized.toDoubleOrNull()
    }
}
