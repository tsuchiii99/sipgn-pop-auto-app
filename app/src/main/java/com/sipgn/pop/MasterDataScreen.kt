package com.sipgn.pop

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.sipgn.pop.data.ArmadaData
import com.sipgn.pop.data.DriverConfig
import com.sipgn.pop.data.GiziRepository
import com.sipgn.pop.data.MasterData
import com.sipgn.pop.data.SchoolData
import kotlinx.coroutines.launch
import java.io.File

private const val CONTOH_FORMAT_ASSET = "CONTOH_FORMAT_GIZI.xlsx"
private const val CONTOH_FORMAT_DISPLAY_NAME = "CONTOH FORMAT GIZI.xlsx"
private const val XLSX_MIME_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

private val ArmadaAccentPalette = listOf(
    Color(0xFF38BDF8), // Blue
    Color(0xFFFACC15), // Yellow
    Color(0xFF4ADE80), // Green
    Color(0xFFC084FC), // Purple
    Color(0xFFFB923C)  // Orange
)

private val ArmadaEmojiPalette = listOf("🔵", "🟡", "🟢", "🟣", "🟠")

private val BgDark       = Color(0xFF0F172A)
private val CardDark     = Color(0xFF1E293B)
private val BorderColor  = Color(0xFF334155)
private val AccentBlue   = Color(0xFF38BDF8)
private val AccentGreen  = Color(0xFF4ADE80)
private val AccentYellow = Color(0xFFFACC15)
private val AccentTeal   = Color(0xFF2DD4BF)
private val BtnBlue      = Color(0xFF2563EB)
private val BtnTeal      = Color(0xFF0D9488)
private val BtnRed       = Color(0xFFDC2626)
private val TextMain     = Color(0xFFF8FAFC)
private val TextMuted    = Color(0xFF94A3B8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MasterDataManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var schools by remember { mutableStateOf(MasterData.schools) }
    var driverCfg by remember { mutableStateOf(MasterData.getDriverConfig(context)) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf("ALL") }

    var editingItem by remember { mutableStateOf<SchoolData?>(null) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var deletingItem by remember { mutableStateOf<SchoolData?>(null) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }

    fun refreshList() {
        MasterData.ensureLoaded(context)
        schools = MasterData.schools
        driverCfg = MasterData.getDriverConfig(context)
    }

    val importCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalArgumentException("Tidak bisa membaca file.")
            val res = MasterData.importSchoolsFromCsv(context, text)
            res.onSuccess { count ->
                refreshList()
                Toast.makeText(
                    context,
                    if (count > 0) "✅ Berhasil import $count data PM dari CSV."
                    else "⚠️ Tidak ada baris valid di file CSV.",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                Toast.makeText(context, "❌ Gagal import CSV: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }.onFailure { err ->
            Toast.makeText(context, "❌ Gagal membuka file: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(Unit) {
        refreshList()
    }

    val filterChips = remember(driverCfg) {
        listOf(
            "ALL" to "Semua",
            "SEKOLAH" to "Sekolah",
            "POSYANDU" to "Posyandu"
        ) + driverCfg.armadas.map { "ARMADA:${it.id}" to it.label }
    }

    val filtered = remember(schools, searchQuery, selectedFilter) {
        schools.filter { item ->
            val matchesFilter = when {
                selectedFilter == "SEKOLAH" -> !item.kategori.equals("Posyandu", ignoreCase = true)
                selectedFilter == "POSYANDU" -> item.kategori.equals("Posyandu", ignoreCase = true)
                selectedFilter.startsWith("ARMADA:") -> {
                    val targetId = selectedFilter.removePrefix("ARMADA:")
                    item.armada.equals(targetId, ignoreCase = true)
                }
                else -> true
            }
            val q = searchQuery.trim().lowercase()
            val matchesQuery = q.isEmpty() ||
                item.nama.lowercase().contains(q) ||
                item.aliases.any { it.lowercase().contains(q) } ||
                item.plat.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    val totalKecil = filtered.sumOf { it.kecil }
    val totalBesar = filtered.sumOf { it.besar }

    Scaffold(
        containerColor = BgDark,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Kelola Data PM",
                            color = AccentBlue,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            "Sekolah & Posyandu (${schools.size} data)",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = TextMain
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            importCsvLauncher.launch(
                                arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")
                            )
                        }
                    ) {
                        Text("Import CSV", color = AccentTeal, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    if (schools.isNotEmpty()) {
                        IconButton(onClick = { showResetConfirm = true }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Hapus Semua PM",
                                tint = Color(0xFFF87171)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CardDark)
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingItem = null
                    showAddDialog = true
                },
                containerColor = BtnTeal,
                contentColor = TextMain
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Tambah PM", fontWeight = FontWeight.Bold)
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Search box
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Cari nama sekolah, posyandu, atau alias...", color = TextMuted, fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AccentBlue) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextMain,
                        unfocusedTextColor = TextMain,
                        focusedBorderColor = AccentBlue,
                        unfocusedBorderColor = BorderColor,
                        focusedContainerColor = CardDark,
                        unfocusedContainerColor = CardDark
                    ),
                    shape = RoundedCornerShape(10.dp)
                )

                // Filter chips (min 44dp touch target)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    filterChips.forEach { (key, label) ->
                        val selected = selectedFilter == key
                        Box(
                            modifier = Modifier
                                .heightIn(min = 42.dp)
                                .background(
                                    if (selected) BtnBlue else CardDark,
                                    RoundedCornerShape(20.dp)
                                )
                                .border(
                                    1.dp,
                                    if (selected) AccentBlue else BorderColor,
                                    RoundedCornerShape(20.dp)
                                )
                                .clickable { selectedFilter = key }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                color = if (selected) TextMain else TextMuted,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                // Summary strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CardDark, RoundedCornerShape(8.dp))
                        .border(1.dp, BorderColor, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Ditampilkan: ${filtered.size} PM", color = AccentBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("K: $totalKecil | B: $totalBesar | Tot: ${totalKecil + totalBesar}", color = AccentGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                // List
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (schools.isEmpty())
                                "Belum ada data PM.\nTekan '+ Tambah PM' untuk menambahkan data Sekolah atau Posyandu SPPG Anda."
                            else
                                "Tidak ada data PM yang cocok dengan pencarian.",
                            color = TextMuted,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 96.dp)
                    ) {
                        items(filtered, key = { it.id }) { item ->
                            val armadaIdx = driverCfg.armadas.indexOfFirst { it.id.equals(item.armada, ignoreCase = true) }
                            val armadaLabel = driverCfg.labelFor(item.armada)
                            val armadaColor = if (armadaIdx >= 0) {
                                ArmadaAccentPalette[armadaIdx % ArmadaAccentPalette.size]
                            } else {
                                TextMuted
                            }
                            PMItemCard(
                                item = item,
                                armadaLabel = armadaLabel,
                                armadaColor = armadaColor,
                                onEdit = {
                                    editingItem = item
                                    showAddDialog = true
                                },
                                onDelete = {
                                    deletingItem = item
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        PMFormDialog(
            initial = editingItem,
            onDismiss = { showAddDialog = false },
            onSave = { saved ->
                if (editingItem == null) {
                    MasterData.addSchool(context, saved)
                } else {
                    MasterData.updateSchool(context, saved)
                }
                refreshList()
                showAddDialog = false
            }
        )
    }

    if (deletingItem != null) {
        val target = deletingItem!!
        AlertDialog(
            onDismissRequest = { deletingItem = null },
            containerColor = CardDark,
            title = { Text("Hapus Data PM?", color = TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Yakin ingin menghapus \"${target.nama}\" dari daftar PM?",
                    color = TextMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        MasterData.deleteSchool(context, target.id)
                        refreshList()
                        deletingItem = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BtnRed)
                ) {
                    Text("Hapus", color = TextMain)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingItem = null }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = CardDark,
            title = { Text("Hapus Semua Data PM?", color = Color(0xFFF87171), fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Semua daftar sekolah dan posyandu (${schools.size} data) akan dikosongkan. Anda bisa menambahkannya lagi kapan saja.",
                    color = TextMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        MasterData.clearAllSchools(context)
                        refreshList()
                        showResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BtnRed)
                ) {
                    Text("Hapus Semua", color = TextMain)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }
}

@Composable
private fun PMItemCard(
    item: SchoolData,
    armadaLabel: String,
    armadaColor: Color,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val isPosyandu = item.kategori.equals("Posyandu", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CardDark, RoundedCornerShape(10.dp))
            .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BadgeChip(
                    text = if (isPosyandu) "Posyandu" else "Sekolah",
                    bg = if (isPosyandu) Color(0xFF134E4A) else Color(0xFF1E3A8A),
                    fg = if (isPosyandu) AccentTeal else AccentBlue
                )
                BadgeChip(
                    text = armadaLabel,
                    bg = Color(0xFF0F172A),
                    fg = armadaColor
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color(0xFF0F172A), RoundedCornerShape(8.dp))
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit", tint = AccentBlue, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color(0xFF2B1215), RoundedCornerShape(8.dp))
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Hapus", tint = Color(0xFFF87171), modifier = Modifier.size(20.dp))
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(item.nama, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)

        if (item.aliases.isNotEmpty()) {
            Text(
                "Alias: ${item.aliases.joinToString(", ")}",
                color = TextMuted,
                fontSize = 11.sp
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Kecil: ${item.kecil}  |  Besar: ${item.besar}  |  Total: ${item.kecil + item.besar}",
                color = AccentGreen,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Text(item.plat, color = TextMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun BadgeChip(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PMFormDialog(
    initial: SchoolData?,
    onDismiss: () -> Unit,
    onSave: (SchoolData) -> Unit
) {
    val context = LocalContext.current
    val driverCfg = remember { MasterData.getDriverConfig(context) }
    val defaultArmadaId = remember(driverCfg) { driverCfg.armadas.firstOrNull()?.id ?: "CAR1" }
    val knownPlats = remember(driverCfg) { driverCfg.allPlats() }

    var kategori by remember { mutableStateOf(initial?.kategori ?: "Sekolah") }
    var nama by remember { mutableStateOf(initial?.nama ?: "") }
    var aliasText by remember { mutableStateOf(initial?.aliases?.joinToString(", ") ?: "") }
    var kecilText by remember { mutableStateOf((initial?.kecil ?: 0).toString()) }
    var besarText by remember { mutableStateOf((initial?.besar ?: 0).toString()) }
    var armada by remember { mutableStateOf(initial?.armada ?: defaultArmadaId) }
    var plat by remember { mutableStateOf(initial?.plat ?: driverCfg.platFor(initial?.armada ?: defaultArmadaId)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        title = {
            Text(
                if (initial == null) "Tambah PM / Sekolah / Posyandu" else "Update Data PM",
                color = AccentBlue,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Jenis PM
                Text("Jenis Penerima Manfaat (PM):", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Sekolah", "Posyandu").forEach { option ->
                        val selected = kategori.equals(option, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .background(if (selected) BtnTeal else BgDark, RoundedCornerShape(8.dp))
                                .border(1.dp, if (selected) AccentTeal else BorderColor, RoundedCornerShape(8.dp))
                                .clickable { kategori = option }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(option, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                // Nama utama
                OutlinedTextField(
                    value = nama,
                    onValueChange = {
                        nama = it
                        errorMsg = null
                    },
                    label = { Text("Nama Sekolah / Posyandu / PM *", color = TextMuted, fontSize = 11.sp) },
                    placeholder = { Text("Contoh: SDN 01 HARAPAN / POSYANDU MELATI", color = TextMuted, fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = dialogTextFieldColors()
                )

                // Alias
                OutlinedTextField(
                    value = aliasText,
                    onValueChange = { aliasText = it },
                    label = { Text("Nama Alias di SIPGN (opsional, pisah koma)", color = TextMuted, fontSize = 11.sp) },
                    placeholder = { Text("Contoh: SD NEGERI 01 HARAPAN, SDN HARAPAN 1", color = TextMuted, fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = dialogTextFieldColors()
                )

                // Porsi Kecil & Besar
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = kecilText,
                        onValueChange = { kecilText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Porsi Kecil", color = TextMuted, fontSize = 11.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = dialogTextFieldColors()
                    )
                    OutlinedTextField(
                        value = besarText,
                        onValueChange = { besarText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Porsi Besar", color = TextMuted, fontSize = 11.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = dialogTextFieldColors()
                    )
                }

                // Armada (mendukung lebih dari 2 armada)
                Text("Pilih Armada Pengantar:", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    driverCfg.armadas.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { option ->
                                val selected = armada.equals(option.id, ignoreCase = true)
                                val driverTxt = option.driverSummary().ifBlank { "Belum diatur" }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .background(if (selected) BtnBlue else BgDark, RoundedCornerShape(8.dp))
                                        .border(1.dp, if (selected) AccentBlue else BorderColor, RoundedCornerShape(8.dp))
                                        .clickable {
                                            armada = option.id
                                            if (plat.isBlank() || knownPlats.contains(plat.trim().uppercase())) {
                                                plat = driverCfg.platFor(option.id)
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${option.label}\n($driverTxt)",
                                        color = TextMain,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                // Plat nomor
                OutlinedTextField(
                    value = plat,
                    onValueChange = { plat = it.uppercase() },
                    label = { Text("Plat Nomor Kendaraan", color = TextMuted, fontSize = 11.sp) },
                    placeholder = { Text("Contoh: N 1234 AB", color = TextMuted, fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = dialogTextFieldColors()
                )

                if (errorMsg != null) {
                    Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = nama.trim().uppercase()
                    if (cleanName.length < 3) {
                        errorMsg = "Nama PM minimal 3 karakter!"
                        return@Button
                    }
                    val aliases = aliasText.split(",")
                        .map { it.trim().uppercase() }
                        .filter { it.isNotEmpty() && it != cleanName }
                        .distinct()
                    val kecil = kecilText.toIntOrNull() ?: 0
                    val besar = besarText.toIntOrNull() ?: 0
                    val finalPlat = plat.trim().uppercase().ifBlank { driverCfg.platFor(armada) }

                    val result = initial?.copy(
                        nama = cleanName,
                        kecil = kecil,
                        besar = besar,
                        armada = armada,
                        plat = finalPlat,
                        kategori = kategori,
                        aliases = aliases
                    ) ?: SchoolData(
                        nama = cleanName,
                        kecil = kecil,
                        besar = besar,
                        armada = armada,
                        plat = finalPlat,
                        kategori = kategori,
                        aliases = aliases
                    )
                    onSave(result)
                },
                colors = ButtonDefaults.buttonColors(containerColor = BtnTeal)
            ) {
                Text("Simpan", color = TextMain, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = TextMuted)
            }
        }
    )
}

@Composable
private fun dialogTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = TextMain,
    unfocusedTextColor = TextMain,
    focusedBorderColor = AccentBlue,
    unfocusedBorderColor = BorderColor,
    focusedContainerColor = BgDark,
    unfocusedContainerColor = BgDark
)

@Composable
fun DriverManagerDialog(
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val initial = remember { MasterData.getDriverConfig(context) }

    var sppgName by remember { mutableStateOf(initial.sppgName) }
    var armadas by remember { mutableStateOf(initial.armadas) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        title = {
            Text(
                "🛵 Kelola SPPG, Armada & Driver",
                color = AccentBlue,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Isi identitas SPPG, plat nomor kendaraan, dan nama driver sesuai SPPG Anda. Tekan '+ Tambah Armada' jika ingin menambah armada baru.",
                    color = TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )

                OutlinedTextField(
                    value = sppgName,
                    onValueChange = { sppgName = it.uppercase() },
                    label = { Text("Nama SPPG (opsional)", color = TextMuted, fontSize = 11.sp) },
                    placeholder = { Text("Contoh: SPPG NUSANTARA 01", color = TextMuted, fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = dialogTextFieldColors()
                )

                armadas.forEachIndexed { idx, armada ->
                    val accent = ArmadaAccentPalette[idx % ArmadaAccentPalette.size]
                    val emoji = ArmadaEmojiPalette[idx % ArmadaEmojiPalette.size]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(BgDark, RoundedCornerShape(10.dp))
                            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "$emoji ${armada.label.ifBlank { "Armada ${idx + 1}" }.uppercase()}",
                                color = accent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                            if (armadas.size > 1) {
                                IconButton(
                                    onClick = {
                                        armadas = armadas.filterIndexed { i, _ -> i != idx }
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Hapus Armada",
                                        tint = Color(0xFFF87171),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = armada.label,
                            onValueChange = { newVal ->
                                armadas = armadas.toMutableList().apply {
                                    this[idx] = armada.copy(label = newVal)
                                }
                            },
                            label = { Text("Nama / Label Armada", color = TextMuted, fontSize = 11.sp) },
                            placeholder = { Text("Contoh: Armada ${idx + 1}", color = TextMuted, fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = dialogTextFieldColors()
                        )

                        OutlinedTextField(
                            value = armada.plat,
                            onValueChange = { newVal ->
                                armadas = armadas.toMutableList().apply {
                                    this[idx] = armada.copy(plat = newVal.uppercase())
                                }
                            },
                            label = { Text("Plat Nomor Kendaraan", color = TextMuted, fontSize = 11.sp) },
                            placeholder = { Text("Contoh: N 1234 AB", color = TextMuted, fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = dialogTextFieldColors()
                        )

                        OutlinedTextField(
                            value = armada.driver1,
                            onValueChange = { newVal ->
                                armadas = armadas.toMutableList().apply {
                                    this[idx] = armada.copy(driver1 = newVal.uppercase())
                                }
                            },
                            label = { Text("Nama Driver 1", color = TextMuted, fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = dialogTextFieldColors()
                        )

                        OutlinedTextField(
                            value = armada.driver2,
                            onValueChange = { newVal ->
                                armadas = armadas.toMutableList().apply {
                                    this[idx] = armada.copy(driver2 = newVal.uppercase())
                                }
                            },
                            label = { Text("Nama Driver 2 (opsional)", color = TextMuted, fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = dialogTextFieldColors()
                        )
                    }
                }

                Button(
                    onClick = {
                        val nextId = MasterData.nextArmadaId(armadas)
                        val nextNumber = armadas.size + 1
                        armadas = armadas + ArmadaData(
                            id = nextId,
                            label = "Armada $nextNumber"
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BtnBlue),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Tambah Armada Baru", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }

                TextButton(
                    onClick = {
                        sppgName = ""
                        armadas = MasterData.defaultArmadas()
                    },
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text("🗑 Kosongkan & Reset ke 2 Armada", color = Color(0xFFF87171), fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    MasterData.saveDriverConfig(
                        context,
                        DriverConfig(
                            sppgName = sppgName.trim().uppercase(),
                            armadas = armadas
                        )
                    )
                    onSaved()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BtnTeal)
            ) {
                Text("Simpan", color = TextMain, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = TextMuted)
            }
        }
    )
}

@Composable
fun GiziSheetDialog(
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var urlText by remember { mutableStateOf(MasterData.getGiziSheetUrl(context)) }
    var localFileName by remember { mutableStateOf(MasterData.getGiziLocalFileName(context)) }
    var localFilePath by remember { mutableStateOf(MasterData.getGiziLocalFilePath(context)) }
    var sourceMode by remember { mutableStateOf(MasterData.getGiziSourceMode(context)) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }
    var isTestSuccess by remember { mutableStateOf(false) }

    val pickExcelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        var displayName = "data_gizi.xlsx"
        runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) displayName = c.getString(idx) ?: displayName
                }
            }
        }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._() -]"), "_")
        val ext = safeName.substringAfterLast('.', "").lowercase().let {
            if (it in setOf("xls", "xlsx", "csv")) ".$it" else ".xlsx"
        }
        val targetDir = File(context.filesDir, "gizi_local").apply { mkdirs() }
        val outFile = File(targetDir, "active_gizi$ext")
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Tidak dapat membuka file.")
        }.onSuccess {
            MasterData.saveGiziLocalFile(context, outFile.absolutePath, displayName)
            localFilePath = outFile.absolutePath
            localFileName = displayName
            sourceMode = MasterData.GIZI_SOURCE_LOCAL
            isTesting = true
            testStatus = "⏳ Memeriksa isi file \"$displayName\"..."
            scope.launch {
                val res = GiziRepository.testLocalGiziFile(outFile, displayName)
                res.onSuccess { msg ->
                    isTestSuccess = true
                    testStatus = msg
                }.onFailure { err ->
                    isTestSuccess = false
                    testStatus = "❌ ${err.message}"
                }
                isTesting = false
            }
        }.onFailure { err ->
            isTestSuccess = false
            testStatus = "❌ Gagal menyalin file: ${err.message}"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        title = {
            Text(
                "📊 Pengaturan Data Gizi",
                color = AccentBlue,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Pilih sumber data gizi SPPG Anda: bisa dari link Google Sheets (online) atau langsung dari file Excel (.xls / .xlsx / .csv) di HP (bisa offline).",
                    color = TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )

                // Pilihan sumber aktif
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        MasterData.GIZI_SOURCE_LOCAL to "📁 File Excel Lokal",
                        MasterData.GIZI_SOURCE_SHEET to "🌐 Google Sheets"
                    ).forEach { (mode, label) ->
                        val selected = sourceMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .background(if (selected) BtnBlue else BgDark, RoundedCornerShape(8.dp))
                                .border(1.dp, if (selected) AccentBlue else BorderColor, RoundedCornerShape(8.dp))
                                .clickable {
                                    sourceMode = mode
                                    testStatus = null
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                color = if (selected) TextMain else TextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Bagian File Excel Lokal (.xls / .xlsx / .csv)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BgDark, RoundedCornerShape(8.dp))
                        .border(
                            1.dp,
                            if (sourceMode == MasterData.GIZI_SOURCE_LOCAL) AccentGreen.copy(alpha = 0.7f) else BorderColor,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "📁 File Excel Gizi (.xls / .xlsx / .csv)",
                        color = AccentGreen,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (localFileName.isNotBlank() && File(localFilePath).exists())
                            "✅ Terpasang: $localFileName"
                        else
                            "Belum ada file Excel gizi yang dipilih.",
                        color = if (localFileName.isNotBlank() && File(localFilePath).exists()) TextMain else TextMuted,
                        fontSize = 10.5.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                pickExcelLauncher.launch(
                                    arrayOf(
                                        "application/vnd.ms-excel",
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "text/csv",
                                        "text/comma-separated-values",
                                        "*/*"
                                    )
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BtnTeal)
                        ) {
                            Text("📁 Pilih File", color = TextMain, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                        if (localFileName.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    MasterData.clearGiziLocalFile(context)
                                    localFileName = ""
                                    localFilePath = ""
                                    if (urlText.isNotBlank()) sourceMode = MasterData.GIZI_SOURCE_SHEET
                                    testStatus = null
                                },
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Text("Hapus", color = Color(0xFFF87171), fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                // Bagian Link Google Sheets
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BgDark, RoundedCornerShape(8.dp))
                        .border(
                            1.dp,
                            if (sourceMode == MasterData.GIZI_SOURCE_SHEET) AccentBlue.copy(alpha = 0.7f) else BorderColor,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "🌐 Link Google Sheets (Online)",
                        color = AccentBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = {
                            urlText = it
                            testStatus = null
                        },
                        label = { Text("Link Google Sheets / Spreadsheet ID", color = TextMuted, fontSize = 11.sp) },
                        placeholder = { Text("https://docs.google.com/spreadsheets/d/...", color = TextMuted, fontSize = 11.sp) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                        colors = dialogTextFieldColors()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (isTesting) return@Button
                                isTesting = true
                                testStatus = "⏳ Menghubungkan ke Google Sheets..."
                                scope.launch {
                                    val res = GiziRepository.testSheetConnection(urlText)
                                    res.onSuccess { msg ->
                                        isTestSuccess = true
                                        testStatus = msg
                                    }.onFailure { err ->
                                        isTestSuccess = false
                                        testStatus = "❌ ${err.message}"
                                    }
                                    isTesting = false
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BtnBlue)
                        ) {
                            Text(
                                if (isTesting) "Menguji..." else "🔍 Tes Koneksi",
                                color = TextMain,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                urlText = ""
                                testStatus = null
                            },
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Text("Kosongkan", color = Color(0xFFF87171), fontSize = 11.5.sp)
                        }
                    }
                }

                if (testStatus != null) {
                    Text(
                        text = testStatus!!,
                        color = if (isTestSuccess) AccentGreen else Color(0xFFF87171),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BgDark, RoundedCornerShape(8.dp))
                        .border(1.dp, BorderColor, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("💡 Cara agar data gizi terbaca:", color = AccentYellow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "• File Excel (.xls / .xlsx / .csv): pilih langsung lewat tombol 'Pilih File' di atas (tidak perlu internet).\n" +
                            "• Google Sheets: klik Bagikan (Share) → 'Siapa saja yang memiliki link (Pelihat)', lalu tempel linknya.\n" +
                            "• Pastikan ada baris tanggal (mis. Jumat, 04 Desember 2026), label PORSI KECIL & PORSI BESAR, serta baris Total Energi (Energi, Protein, Lemak, KH, Serat).",
                        color = TextMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BgDark, RoundedCornerShape(8.dp))
                        .border(1.dp, AccentTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "📄 Contoh Format Spreadsheet Gizi",
                        color = AccentTeal,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Gunakan file \"$CONTOH_FORMAT_DISPLAY_NAME\" sebagai acuan format. Bisa langsung dibuka atau dibagikan / di-upload ke Google Drive lalu dijadikan Google Sheets.",
                        color = TextMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { openContohFormatGizi(context) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BtnTeal)
                        ) {
                            Text("📄 Buka Contoh", color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { shareContohFormatGizi(context) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text("📤 Bagikan / Simpan", color = AccentBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = urlText.trim()
                    if (trimmed.isEmpty()) {
                        MasterData.clearGiziSheetUrl(context)
                    } else if (MasterData.parseSheetTarget(trimmed) == null) {
                        isTestSuccess = false
                        testStatus = "❌ Format link Google Sheets tidak valid."
                        return@Button
                    } else {
                        MasterData.saveGiziSheetUrl(context, trimmed)
                    }
                    if (sourceMode == MasterData.GIZI_SOURCE_LOCAL && localFilePath.isNotBlank() && File(localFilePath).exists()) {
                        MasterData.setGiziSourceMode(context, MasterData.GIZI_SOURCE_LOCAL)
                    } else if (trimmed.isNotBlank()) {
                        MasterData.setGiziSourceMode(context, MasterData.GIZI_SOURCE_SHEET)
                    }
                    onSaved()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BtnTeal)
            ) {
                Text("Simpan", color = TextMain, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = TextMuted)
            }
        }
    )
}

private fun prepareContohFormatGiziFile(context: Context): File? {
    return runCatching {
        val dir = File(context.cacheDir, "contoh_format").apply {
            if (!exists()) mkdirs()
        }
        val outFile = File(dir, CONTOH_FORMAT_DISPLAY_NAME)
        context.assets.open(CONTOH_FORMAT_ASSET).use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        outFile
    }.getOrNull()
}

private fun openContohFormatGizi(context: Context) {
    val file = prepareContohFormatGiziFile(context)
    if (file == null) {
        Toast.makeText(context, "Gagal menyiapkan file contoh format gizi.", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, XLSX_MIME_TYPE)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(viewIntent)
    }.onFailure {
        Toast.makeText(
            context,
            "Tidak ada aplikasi pembuka Excel/Sheets. Membuka menu Bagikan / Simpan...",
            Toast.LENGTH_SHORT
        ).show()
        shareContohFormatGizi(context)
    }
}

private fun shareContohFormatGizi(context: Context) {
    val file = prepareContohFormatGiziFile(context)
    if (file == null) {
        Toast.makeText(context, "Gagal menyiapkan file contoh format gizi.", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = XLSX_MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, CONTOH_FORMAT_DISPLAY_NAME)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(sendIntent, "Bagikan / Simpan $CONTOH_FORMAT_DISPLAY_NAME").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(chooser)
    }.onFailure {
        Toast.makeText(context, "Tidak ada aplikasi untuk membagikan file.", Toast.LENGTH_SHORT).show()
    }
}
