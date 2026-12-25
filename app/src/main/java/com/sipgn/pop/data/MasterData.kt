package com.sipgn.pop.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// =====================================================================
// DATA MODEL
// =====================================================================
data class SchoolData(
    val nama: String,
    val kecil: Int,
    val besar: Int,
    val armada: String, // ID armada dinamis, mis. "CAR1", "CAR2", "CAR3", ...
    val plat: String,
    val kategori: String = "Sekolah", // "Sekolah" atau "Posyandu"
    val aliases: List<String> = emptyList(),
    val id: String = UUID.randomUUID().toString()
)

data class ArmadaData(
    val id: String,
    val label: String,
    val plat: String = "",
    val driver1: String = "",
    val driver2: String = ""
) {
    fun driverSummary(): String =
        listOf(driver1, driver2).filter { it.isNotBlank() }.joinToString("/")
}

data class DriverConfig(
    val sppgName: String = "",
    val armadas: List<ArmadaData> = MasterData.defaultArmadas()
) {
    fun getArmada(id: String): ArmadaData? =
        armadas.firstOrNull { it.id.equals(id, ignoreCase = true) }

    fun platFor(armadaId: String): String =
        getArmada(armadaId)?.plat.orEmpty()

    fun labelFor(armadaId: String): String =
        getArmada(armadaId)?.label ?: armadaId

    fun allPlats(): Set<String> =
        armadas.map { it.plat.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    fun hasAnyDriver(): Boolean =
        armadas.any { it.driver1.isNotBlank() || it.driver2.isNotBlank() }
}

data class SheetTarget(
    val spreadsheetId: String?,
    val preferredGid: String?,
    val directCsvUrl: String?
)

// =====================================================================
// MASTER DATA SPPG (Generic / Multi-SPPG)
// Semua data PM, Armada, Driver, dan Link Google Sheets Gizi
// diisi mandiri oleh masing-masing SPPG dan tersimpan di SharedPreferences.
// =====================================================================
object MasterData {

    private const val PREFS_NAME = "sipgn_prefs"
    private const val KEY_CUSTOM_SCHOOLS = "sppg_schools_json_v2"
    private const val KEY_SPPG_NAME = "sppg_name_v1"
    private const val KEY_ARMADAS_JSON = "sppg_armadas_json_v1"
    private const val KEY_CAR1_PLAT = "sppg_car1_plat_v1"
    private const val KEY_CAR2_PLAT = "sppg_car2_plat_v1"
    private const val KEY_CAR1_DRIVER1 = "sppg_car1_driver1_v1"
    private const val KEY_CAR1_DRIVER2 = "sppg_car1_driver2_v1"
    private const val KEY_CAR2_DRIVER1 = "sppg_car2_driver1_v1"
    private const val KEY_CAR2_DRIVER2 = "sppg_car2_driver2_v1"
    private const val KEY_GIZI_SHEET_URL = "sppg_gizi_sheet_url_v1"
    private const val KEY_GIZI_LOCAL_PATH = "sppg_gizi_local_path_v1"
    private const val KEY_GIZI_LOCAL_NAME = "sppg_gizi_local_name_v1"
    private const val KEY_GIZI_SOURCE = "sppg_gizi_source_v1"

    const val GIZI_SOURCE_SHEET = "sheet"
    const val GIZI_SOURCE_LOCAL = "local"

    const val KEY_PRESENSI_C1_1 = "driver_c1_1"
    const val KEY_PRESENSI_C1_2 = "driver_c1_2"
    const val KEY_PRESENSI_C2_1 = "driver_c2_1"
    const val KEY_PRESENSI_C2_2 = "driver_c2_2"

    fun defaultArmadas(): List<ArmadaData> = listOf(
        ArmadaData(id = "CAR1", label = "Armada 1"),
        ArmadaData(id = "CAR2", label = "Armada 2")
    )

    fun nextArmadaId(existing: List<ArmadaData>): String {
        val maxNum = existing.mapNotNull { armada ->
            Regex("""^CAR(\d+)$""", RegexOption.IGNORE_CASE)
                .matchEntire(armada.id.trim())
                ?.groupValues?.get(1)
                ?.toIntOrNull()
        }.maxOrNull() ?: 0
        return "CAR${maxOf(maxNum, existing.size) + 1}"
    }

    fun presensiKey(armadaId: String, slot: Int): String {
        return when (armadaId.uppercase()) {
            "CAR1" -> if (slot == 2) KEY_PRESENSI_C1_2 else KEY_PRESENSI_C1_1
            "CAR2" -> if (slot == 2) KEY_PRESENSI_C2_2 else KEY_PRESENSI_C2_1
            else -> "driver_${armadaId.lowercase()}_$slot"
        }
    }

    private var isLoaded = false
    var onMasterDataChanged: (() -> Unit)? = null
    var onDriverConfigChanged: (() -> Unit)? = null
    var onGiziSheetChanged: (() -> Unit)? = null

    private val _schools: MutableList<SchoolData> = mutableListOf()

    val schools: List<SchoolData>
        get() = _schools.toList()

    // ----------------------------------------------------------------
    // Link Google Sheets Gizi (diisi per SPPG)
    // ----------------------------------------------------------------
    fun getGiziSheetUrl(context: Context): String =
        getGiziSheetUrl(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun getGiziSheetUrl(prefs: SharedPreferences): String =
        prefs.getString(KEY_GIZI_SHEET_URL, "")?.trim().orEmpty()

    fun saveGiziSheetUrl(context: Context, rawUrl: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_GIZI_SHEET_URL, rawUrl.trim())
            .putString(KEY_GIZI_SOURCE, GIZI_SOURCE_SHEET)
            .apply()
        onGiziSheetChanged?.invoke()
    }

    fun clearGiziSheetUrl(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_GIZI_SHEET_URL).apply()
        if (getGiziLocalFilePath(prefs).isNotBlank()) {
            prefs.edit().putString(KEY_GIZI_SOURCE, GIZI_SOURCE_LOCAL).apply()
        }
        onGiziSheetChanged?.invoke()
    }

    // ----------------------------------------------------------------
    // File Excel / CSV Gizi Lokal (.xls / .xlsx / .csv)
    // ----------------------------------------------------------------
    fun getGiziLocalFilePath(context: Context): String =
        getGiziLocalFilePath(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun getGiziLocalFilePath(prefs: SharedPreferences): String =
        prefs.getString(KEY_GIZI_LOCAL_PATH, "")?.trim().orEmpty()

    fun getGiziLocalFileName(context: Context): String =
        getGiziLocalFileName(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun getGiziLocalFileName(prefs: SharedPreferences): String =
        prefs.getString(KEY_GIZI_LOCAL_NAME, "")?.trim().orEmpty()

    fun getGiziSourceMode(context: Context): String =
        getGiziSourceMode(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun getGiziSourceMode(prefs: SharedPreferences): String {
        val saved = prefs.getString(KEY_GIZI_SOURCE, "").orEmpty()
        val hasLocal = getGiziLocalFilePath(prefs).isNotBlank() && java.io.File(getGiziLocalFilePath(prefs)).exists()
        val hasSheet = getGiziSheetUrl(prefs).isNotBlank()
        return when {
            saved == GIZI_SOURCE_LOCAL && hasLocal -> GIZI_SOURCE_LOCAL
            saved == GIZI_SOURCE_SHEET && hasSheet -> GIZI_SOURCE_SHEET
            hasLocal -> GIZI_SOURCE_LOCAL
            else -> GIZI_SOURCE_SHEET
        }
    }

    fun setGiziSourceMode(context: Context, mode: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_GIZI_SOURCE, mode).apply()
        onGiziSheetChanged?.invoke()
    }

    fun saveGiziLocalFile(context: Context, filePath: String, displayName: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_GIZI_LOCAL_PATH, filePath)
            .putString(KEY_GIZI_LOCAL_NAME, displayName)
            .putString(KEY_GIZI_SOURCE, GIZI_SOURCE_LOCAL)
            .apply()
        onGiziSheetChanged?.invoke()
    }

    fun clearGiziLocalFile(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oldPath = getGiziLocalFilePath(prefs)
        if (oldPath.isNotBlank()) {
            runCatching { java.io.File(oldPath).delete() }
        }
        val editor = prefs.edit()
            .remove(KEY_GIZI_LOCAL_PATH)
            .remove(KEY_GIZI_LOCAL_NAME)
        if (getGiziSheetUrl(prefs).isNotBlank()) {
            editor.putString(KEY_GIZI_SOURCE, GIZI_SOURCE_SHEET)
        }
        editor.apply()
        onGiziSheetChanged?.invoke()
    }

    fun parseSheetTarget(rawInput: String): SheetTarget? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null

        // Link "Publish to the web" (/spreadsheets/d/e/...)
        if (input.contains("/spreadsheets/d/e/", ignoreCase = true)) {
            val gid = Regex("""[?&#]gid=(\d+)""").find(input)?.groupValues?.get(1)
            val csvUrl = when {
                input.contains("output=csv", ignoreCase = true) -> input
                input.contains("/pubhtml", ignoreCase = true) -> {
                    val base = input.substringBefore("/pubhtml") + "/pub?output=csv"
                    if (gid != null) "$base&single=true&gid=$gid" else base
                }
                input.contains("/pub", ignoreCase = true) -> {
                    val sep = if (input.contains("?")) "&" else "?"
                    "${input}${sep}output=csv"
                }
                else -> input
            }
            return SheetTarget(spreadsheetId = null, preferredGid = gid, directCsvUrl = csvUrl)
        }

        // Link standar Google Sheets: https://docs.google.com/spreadsheets/d/<ID>/...
        val idMatch = Regex("""/spreadsheets/d/([a-zA-Z0-9_-]+)""").find(input)
        val gidMatch = Regex("""[?&#]gid=(\d+)""").find(input)
        if (idMatch != null) {
            return SheetTarget(
                spreadsheetId = idMatch.groupValues[1],
                preferredGid = gidMatch?.groupValues?.get(1),
                directCsvUrl = null
            )
        }

        // Jika pengguna menempelkan Spreadsheet ID langsung
        if (Regex("""^[a-zA-Z0-9_-]{20,}$""").matches(input)) {
            return SheetTarget(
                spreadsheetId = input,
                preferredGid = null,
                directCsvUrl = null
            )
        }

        // URL CSV eksternal langsung
        if (input.startsWith("http://", ignoreCase = true) || input.startsWith("https://", ignoreCase = true)) {
            return SheetTarget(spreadsheetId = null, preferredGid = null, directCsvUrl = input)
        }

        return null
    }

    fun buildSpreadsheetCsvUrl(spreadsheetId: String, gid: String? = null): String =
        if (!gid.isNullOrBlank()) {
            "https://docs.google.com/spreadsheets/d/$spreadsheetId/gviz/tq?tqx=out:csv&gid=$gid"
        } else {
            "https://docs.google.com/spreadsheets/d/$spreadsheetId/gviz/tq?tqx=out:csv"
        }

    fun buildSpreadsheetExportCsvUrl(spreadsheetId: String, gid: String? = null): String =
        if (!gid.isNullOrBlank()) {
            "https://docs.google.com/spreadsheets/d/$spreadsheetId/export?format=csv&gid=$gid"
        } else {
            "https://docs.google.com/spreadsheets/d/$spreadsheetId/export?format=csv"
        }

    fun buildSpreadsheetHtmlViewUrl(spreadsheetId: String): String =
        "https://docs.google.com/spreadsheets/d/$spreadsheetId/htmlview"

    // ----------------------------------------------------------------
    // Persistence Data PM via SharedPreferences
    // ----------------------------------------------------------------
    fun ensureLoaded(context: Context) {
        if (isLoaded) return
        synchronized(this) {
            if (isLoaded) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonStr = prefs.getString(KEY_CUSTOM_SCHOOLS, null)
            _schools.clear()
            if (!jsonStr.isNullOrBlank()) {
                val parsed = parseJson(jsonStr)
                if (parsed != null) {
                    _schools.addAll(parsed)
                }
            }
            isLoaded = true
        }
    }

    private fun persist(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CUSTOM_SCHOOLS, toJson(_schools)).apply()
        onMasterDataChanged?.invoke()
    }

    fun addSchool(context: Context, item: SchoolData) {
        ensureLoaded(context)
        _schools.add(item)
        persist(context)
    }

    fun updateSchool(context: Context, updated: SchoolData) {
        ensureLoaded(context)
        val idx = _schools.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            _schools[idx] = updated
        } else {
            _schools.add(updated)
        }
        persist(context)
    }

    fun deleteSchool(context: Context, id: String) {
        ensureLoaded(context)
        _schools.removeAll { it.id == id }
        persist(context)
    }

    fun clearAllSchools(context: Context) {
        _schools.clear()
        isLoaded = true
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_CUSTOM_SCHOOLS).apply()
        onMasterDataChanged?.invoke()
    }

    private fun toJson(list: List<SchoolData>): String {
        val arr = JSONArray()
        list.forEach { s ->
            val obj = JSONObject().apply {
                put("id", s.id)
                put("nama", s.nama)
                put("kecil", s.kecil)
                put("besar", s.besar)
                put("armada", s.armada)
                put("plat", s.plat)
                put("kategori", s.kategori)
                put("aliases", JSONArray(s.aliases))
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun parseJson(jsonStr: String): List<SchoolData>? {
        return try {
            val arr = JSONArray(jsonStr)
            val result = mutableListOf<SchoolData>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val aliasesArr = obj.optJSONArray("aliases")
                val aliases = mutableListOf<String>()
                if (aliasesArr != null) {
                    for (j in 0 until aliasesArr.length()) {
                        val a = aliasesArr.optString(j).trim()
                        if (a.isNotEmpty()) aliases.add(a)
                    }
                }
                val armada = obj.optString("armada", "CAR1")
                result.add(
                    SchoolData(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        nama = obj.optString("nama", "").trim(),
                        kecil = obj.optInt("kecil", 0),
                        besar = obj.optInt("besar", 0),
                        armada = armada,
                        plat = obj.optString("plat", "").trim(),
                        kategori = obj.optString("kategori", "Sekolah"),
                        aliases = aliases
                    )
                )
            }
            result.filter { it.nama.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** Daftar datar termasuk alias untuk matching di JS WebView */
    fun getExpandedSchools(): List<SchoolData> {
        val expanded = mutableListOf<SchoolData>()
        _schools.forEach { s ->
            expanded.add(s)
            s.aliases.forEach { alias ->
                if (alias.isNotBlank()) {
                    expanded.add(s.copy(nama = alias.trim()))
                }
            }
        }
        return expanded
    }

    // ----------------------------------------------------------------
    // Fuzzy match — cek nama utama dan semua alias
    // ----------------------------------------------------------------
    fun findMatchingSchool(rawText: String): SchoolData? {
        val cleanRaw = rawText.uppercase()
            .replace(Regex("KAB\\.?\\s*[A-Z]+"), "")
            .replace(Regex("[^A-Z0-9]"), "")

        if (cleanRaw.length < 3) return null

        val allCandidates = mutableListOf<Pair<String, SchoolData>>()
        _schools.forEach { s ->
            allCandidates.add(s.nama to s)
            s.aliases.forEach { a ->
                if (a.isNotBlank()) allCandidates.add(a to s)
            }
        }

        // 1. Exact
        allCandidates.find { (name, _) ->
            cleanSchool(name) == cleanRaw
        }?.let { return it.second }

        // 2. rawText contains school name
        allCandidates.find { (name, _) ->
            val c = cleanSchool(name)
            c.isNotEmpty() && cleanRaw.contains(c)
        }?.let { return it.second }

        // 3. School name contains rawText (fuzzy)
        if (cleanRaw.length >= 6) {
            allCandidates.find { (name, _) ->
                cleanSchool(name).contains(cleanRaw)
            }?.let { return it.second }
        }

        return null
    }

    private fun cleanSchool(name: String): String =
        name.uppercase()
            .replace(Regex("[^A-Z0-9]"), "")

    // ----------------------------------------------------------------
    // Konfigurasi Identitas SPPG, Plat Armada, & Nama Driver
    // ----------------------------------------------------------------
    fun getDriverConfig(context: Context): DriverConfig =
        getDriverConfig(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun getDriverConfig(prefs: SharedPreferences): DriverConfig {
        val sppg = prefs.getString(KEY_SPPG_NAME, "")?.trim().orEmpty()
        val armadasJson = prefs.getString(KEY_ARMADAS_JSON, null)
        val armadas = if (!armadasJson.isNullOrBlank()) {
            parseArmadasJson(armadasJson).takeIf { !it.isNullOrEmpty() } ?: defaultArmadas()
        } else {
            // Migrasi otomatis dari konfigurasi lama (2 armada)
            val p1 = prefs.getString(KEY_CAR1_PLAT, "")?.trim()?.uppercase().orEmpty()
            val p2 = prefs.getString(KEY_CAR2_PLAT, "")?.trim()?.uppercase().orEmpty()
            val d1 = prefs.getString(KEY_CAR1_DRIVER1, "")?.trim()?.uppercase().orEmpty()
            val d2 = prefs.getString(KEY_CAR1_DRIVER2, "")?.trim()?.uppercase().orEmpty()
            val w1 = prefs.getString(KEY_CAR2_DRIVER1, "")?.trim()?.uppercase().orEmpty()
            val w2 = prefs.getString(KEY_CAR2_DRIVER2, "")?.trim()?.uppercase().orEmpty()
            listOf(
                ArmadaData(id = "CAR1", label = "Armada 1", plat = p1, driver1 = d1, driver2 = d2),
                ArmadaData(id = "CAR2", label = "Armada 2", plat = p2, driver1 = w1, driver2 = w2)
            )
        }
        return DriverConfig(
            sppgName = sppg,
            armadas = armadas
        )
    }

    fun saveDriverConfig(context: Context, config: DriverConfig) {
        val normalized = config.armadas.mapIndexed { idx, a ->
            val id = a.id.trim().uppercase().ifBlank { "CAR${idx + 1}" }
            val label = a.label.trim().ifBlank { "Armada ${idx + 1}" }
            ArmadaData(
                id = id,
                label = label,
                plat = a.plat.trim().uppercase(),
                driver1 = a.driver1.trim().uppercase(),
                driver2 = a.driver2.trim().uppercase()
            )
        }.ifEmpty { defaultArmadas() }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_SPPG_NAME, config.sppgName.trim().uppercase())
            .putString(KEY_ARMADAS_JSON, armadasToJson(normalized))
            .remove(KEY_CAR1_PLAT)
            .remove(KEY_CAR1_DRIVER1)
            .remove(KEY_CAR1_DRIVER2)
            .remove(KEY_CAR2_PLAT)
            .remove(KEY_CAR2_DRIVER1)
            .remove(KEY_CAR2_DRIVER2)
            .apply()
        onDriverConfigChanged?.invoke()
    }

    fun clearDriverConfig(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_SPPG_NAME)
            .remove(KEY_ARMADAS_JSON)
            .remove(KEY_CAR1_PLAT)
            .remove(KEY_CAR1_DRIVER1)
            .remove(KEY_CAR1_DRIVER2)
            .remove(KEY_CAR2_PLAT)
            .remove(KEY_CAR2_DRIVER1)
            .remove(KEY_CAR2_DRIVER2)
            .apply()
        onDriverConfigChanged?.invoke()
    }

    private fun armadasToJson(list: List<ArmadaData>): String {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("label", a.label)
                    put("plat", a.plat)
                    put("driver1", a.driver1)
                    put("driver2", a.driver2)
                }
            )
        }
        return arr.toString()
    }

    private fun parseArmadasJson(jsonStr: String): List<ArmadaData>? {
        return try {
            val arr = JSONArray(jsonStr)
            val result = mutableListOf<ArmadaData>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id", "CAR${i + 1}").trim().uppercase().ifBlank { "CAR${i + 1}" }
                val label = obj.optString("label", "Armada ${i + 1}").trim().ifBlank { "Armada ${i + 1}" }
                result.add(
                    ArmadaData(
                        id = id,
                        label = label,
                        plat = obj.optString("plat", "").trim().uppercase(),
                        driver1 = obj.optString("driver1", "").trim().uppercase(),
                        driver2 = obj.optString("driver2", "").trim().uppercase()
                    )
                )
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    // ----------------------------------------------------------------
    // Kurir aktif berdasarkan presensi & nama driver terbaru
    // ----------------------------------------------------------------
    fun getActiveDriver(armadaId: String, prefs: SharedPreferences): String {
        val cfg = getDriverConfig(prefs)
        val armada = cfg.getArmada(armadaId) ?: return ""
        val d1 = armada.driver1
        val d2 = armada.driver2
        val slot1On = prefs.getBoolean(presensiKey(armada.id, 1), true) && d1.isNotBlank()
        val slot2On = prefs.getBoolean(presensiKey(armada.id, 2), true) && d2.isNotBlank()
        return when {
            slot1On && slot2On -> "$d1 / $d2"
            slot1On -> d1
            slot2On -> d2
            d1.isNotBlank() && d2.isNotBlank() -> "$d1 / $d2"
            d1.isNotBlank() -> d1
            else -> d2
        }
    }

    fun resolvePlat(school: SchoolData, prefs: SharedPreferences): String {
        if (school.plat.isNotBlank()) return school.plat
        return getDriverConfig(prefs).platFor(school.armada)
    }

    // ----------------------------------------------------------------
    // Unique schools untuk Rekap Modal
    // ----------------------------------------------------------------
    fun getUniqueSchools(): List<SchoolData> = _schools.toList()

    // ----------------------------------------------------------------
    // Export / Import Backup Lengkap SPPG (.json)
    // ----------------------------------------------------------------
    fun exportBackupJson(context: Context): String {
        ensureLoaded(context)
        val cfg = getDriverConfig(context)
        return JSONObject().apply {
            put("app", "SIPGN_POP")
            put("version", 2)
            put("sppgName", cfg.sppgName)
            put("giziSheetUrl", getGiziSheetUrl(context))
            put("armadas", JSONArray(armadasToJson(cfg.armadas)))
            put("schools", JSONArray(toJson(_schools)))
        }.toString(2)
    }

    fun importBackupJson(context: Context, jsonStr: String): Result<String> {
        return runCatching {
            val obj = JSONObject(jsonStr)
            val sppgName = obj.optString("sppgName", "").trim().uppercase()
            val sheetUrl = obj.optString("giziSheetUrl", "").trim()
            val armadasArr = obj.optJSONArray("armadas")
            val schoolsArr = obj.optJSONArray("schools")
                ?: throw IllegalArgumentException("File backup tidak memiliki data 'schools'.")

            val parsedArmadas = if (armadasArr != null) {
                parseArmadasJson(armadasArr.toString()).orEmpty()
            } else {
                emptyList()
            }
            val parsedSchools = parseJson(schoolsArr.toString())
                ?: throw IllegalArgumentException("Format data PM pada file backup tidak valid.")

            saveDriverConfig(
                context,
                DriverConfig(
                    sppgName = sppgName,
                    armadas = if (parsedArmadas.isNotEmpty()) parsedArmadas else defaultArmadas()
                )
            )
            if (sheetUrl.isNotBlank()) {
                saveGiziSheetUrl(context, sheetUrl)
            }
            _schools.clear()
            _schools.addAll(parsedSchools)
            isLoaded = true
            persist(context)

            val label = sppgName.ifBlank { "SPPG" }
            "Berhasil import $label: ${parsedSchools.size} PM, ${if (parsedArmadas.isNotEmpty()) parsedArmadas.size else 2} armada."
        }
    }

    // ----------------------------------------------------------------
    // Import Massal Data PM dari CSV
    // Kolom didukung: nama, kecil, besar, armada, plat, kategori, alias
    // ----------------------------------------------------------------
    fun importSchoolsFromCsv(context: Context, csvText: String): Result<Int> {
        return runCatching {
            ensureLoaded(context)
            val lines = csvText.replace("\uFEFF", "")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            if (lines.isEmpty()) throw IllegalArgumentException("File CSV kosong.")

            val headerLine = lines.first()
            val delimiter = if (headerLine.count { it == ';' } > headerLine.count { it == ',' }) ';' else ','

            fun splitCsv(line: String): List<String> {
                val out = mutableListOf<String>()
                val sb = StringBuilder()
                var inQuotes = false
                var i = 0
                while (i < line.length) {
                    val ch = line[i]
                    when {
                        ch == '"' -> {
                            if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                                sb.append('"')
                                i++
                            } else {
                                inQuotes = !inQuotes
                            }
                        }
                        ch == delimiter && !inQuotes -> {
                            out.add(sb.toString().trim())
                            sb.setLength(0)
                        }
                        else -> sb.append(ch)
                    }
                    i++
                }
                out.add(sb.toString().trim())
                return out
            }

            val firstCols = splitCsv(headerLine).map { it.lowercase() }
            val hasHeader = firstCols.any { it.contains("nama") || it.contains("kecil") || it.contains("besar") }
            val dataLines = if (hasHeader) lines.drop(1) else lines

            val idxNama = if (hasHeader) firstCols.indexOfFirst { it.contains("nama") }.takeIf { it >= 0 } ?: 0 else 0
            val idxKecil = if (hasHeader) firstCols.indexOfFirst { it.contains("kecil") } else 1
            val idxBesar = if (hasHeader) firstCols.indexOfFirst { it.contains("besar") } else 2
            val idxArmada = if (hasHeader) firstCols.indexOfFirst { it.contains("armada") } else 3
            val idxPlat = if (hasHeader) firstCols.indexOfFirst { it.contains("plat") || it.contains("nopol") } else 4
            val idxKategori = if (hasHeader) firstCols.indexOfFirst { it.contains("kategori") || it.contains("jenis") } else 5
            val idxAlias = if (hasHeader) firstCols.indexOfFirst { it.contains("alias") } else 6

            val cfg = getDriverConfig(context)
            val defaultArmadaId = cfg.armadas.firstOrNull()?.id ?: "CAR1"
            var added = 0

            dataLines.forEach { rawLine ->
                val cols = splitCsv(rawLine)
                val nama = cols.getOrNull(idxNama)?.trim()?.uppercase().orEmpty()
                if (nama.length < 3) return@forEach

                val kecil = cols.getOrNull(idxKecil)?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                val besar = cols.getOrNull(idxBesar)?.filter { it.isDigit() }?.toIntOrNull() ?: 0
                val rawArmada = cols.getOrNull(idxArmada)?.trim().orEmpty()
                val armadaId = when {
                    rawArmada.isBlank() -> defaultArmadaId
                    cfg.armadas.any { it.id.equals(rawArmada, true) } -> rawArmada.uppercase()
                    rawArmada.startsWith("armada", true) -> {
                        val num = rawArmada.filter { it.isDigit() }
                        if (num.isNotEmpty()) "CAR$num" else defaultArmadaId
                    }
                    Regex("""^\d+$""").matches(rawArmada) -> "CAR$rawArmada"
                    else -> defaultArmadaId
                }
                val plat = cols.getOrNull(idxPlat)?.trim()?.uppercase().orEmpty()
                    .ifBlank { cfg.platFor(armadaId) }
                val rawKat = cols.getOrNull(idxKategori)?.trim().orEmpty()
                val kategori = if (rawKat.contains("posyandu", true)) "Posyandu" else "Sekolah"
                val aliases = cols.getOrNull(idxAlias)?.split("|", ";")
                    ?.map { it.trim().uppercase() }
                    ?.filter { it.isNotEmpty() && it != nama }
                    .orEmpty()

                val existingIdx = _schools.indexOfFirst { it.nama.equals(nama, true) }
                val item = SchoolData(
                    id = if (existingIdx >= 0) _schools[existingIdx].id else UUID.randomUUID().toString(),
                    nama = nama,
                    kecil = kecil,
                    besar = besar,
                    armada = armadaId,
                    plat = plat,
                    kategori = kategori,
                    aliases = aliases
                )
                if (existingIdx >= 0) _schools[existingIdx] = item else _schools.add(item)
                added++
            }

            if (added > 0) persist(context)
            added
        }
    }

    // ----------------------------------------------------------------
    // Tracker Pengiriman Harian & Laporan WhatsApp
    // Status per sekolah per tanggal: 0 = belum, 1 = dikirim, 2 = selesai/diambil
    // ----------------------------------------------------------------
    private const val KEY_DAILY_TRACKER_DATE = "sipgn_daily_tracker_date"
    private const val KEY_DAILY_TRACKER_JSON = "sipgn_daily_tracker_json"

    private fun todayIso(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    private fun loadDailyStatusMap(prefs: SharedPreferences): MutableMap<String, Int> {
        val today = todayIso()
        val savedDate = prefs.getString(KEY_DAILY_TRACKER_DATE, "")
        if (savedDate != today) {
            prefs.edit()
                .putString(KEY_DAILY_TRACKER_DATE, today)
                .putString(KEY_DAILY_TRACKER_JSON, "{}")
                .apply()
            return mutableMapOf()
        }
        val raw = prefs.getString(KEY_DAILY_TRACKER_JSON, "{}").orEmpty()
        val map = mutableMapOf<String, Int>()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k -> map[k] = obj.optInt(k, 0) }
        }
        return map
    }

    fun getDailyStatus(context: Context, schoolId: String): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return loadDailyStatusMap(prefs)[schoolId] ?: 0
    }

    fun getAllDailyStatuses(context: Context): Map<String, Int> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return loadDailyStatusMap(prefs)
    }

    fun setDailyStatus(context: Context, schoolId: String, status: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val map = loadDailyStatusMap(prefs)
        if (status <= 0) map.remove(schoolId) else map[schoolId] = status.coerceIn(0, 2)
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit()
            .putString(KEY_DAILY_TRACKER_DATE, todayIso())
            .putString(KEY_DAILY_TRACKER_JSON, obj.toString())
            .apply()
    }

    fun markSchoolSentByName(context: Context, schoolName: String) {
        ensureLoaded(context)
        val match = _schools.firstOrNull { it.nama.equals(schoolName.trim(), ignoreCase = true) }
            ?: findMatchingSchool(schoolName)
            ?: return
        val current = getDailyStatus(context, match.id)
        if (current < 1) setDailyStatus(context, match.id, 1)
    }

    fun buildWhatsAppSummary(context: Context): String {
        ensureLoaded(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cfg = getDriverConfig(prefs)
        val statuses = loadDailyStatusMap(prefs)
        val dateDisp = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US).format(java.util.Date())
        val sb = StringBuilder()
        sb.appendLine("📋 *LAPORAN HARIAN ${cfg.sppgName.ifBlank { "SPPG" }}*")
        sb.appendLine("📅 Tanggal: $dateDisp")
        sb.appendLine()

        var grandK = 0
        var grandB = 0
        var doneCount = 0
        val knownIds = cfg.armadas.map { it.id.uppercase() }.toSet()

        cfg.armadas.forEach { armada ->
            val list = _schools.filter { it.armada.equals(armada.id, true) }
            val sumK = list.sumOf { it.kecil }
            val sumB = list.sumOf { it.besar }
            grandK += sumK
            grandB += sumB
            val driver = getActiveDriver(armada.id, prefs).ifBlank { "-" }
            sb.appendLine("*${armada.label}* (${armada.plat.ifBlank { "-" }}) | Driver: $driver")
            sb.appendLine("Subtotal: K=$sumK | B=$sumB | Tot=${sumK + sumB}")
            list.forEach { s ->
                val st = statuses[s.id] ?: 0
                if (st >= 1) doneCount++
                val icon = when (st) {
                    2 -> "✅"
                    1 -> "🚚"
                    else -> "⬜"
                }
                sb.appendLine("$icon ${s.nama} (K:${s.kecil} B:${s.besar})")
            }
            sb.appendLine()
        }

        val others = _schools.filter { !knownIds.contains(it.armada.uppercase()) }
        if (others.isNotEmpty()) {
            grandK += others.sumOf { it.kecil }
            grandB += others.sumOf { it.besar }
            sb.appendLine("*Armada Lain*")
            others.forEach { s ->
                val st = statuses[s.id] ?: 0
                if (st >= 1) doneCount++
                val icon = when (st) {
                    2 -> "✅"
                    1 -> "🚚"
                    else -> "⬜"
                }
                sb.appendLine("$icon ${s.nama} (K:${s.kecil} B:${s.besar})")
            }
            sb.appendLine()
        }

        sb.appendLine("Total Keseluruhan: K=$grandK | B=$grandB | Jumlah=${grandK + grandB}")
        sb.appendLine("Progress: $doneCount / ${_schools.size} PM terproses")
        return sb.toString().trim()
    }
}
