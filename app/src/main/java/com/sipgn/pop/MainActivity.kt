package com.sipgn.pop

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sipgn.pop.data.DriverConfig
import com.sipgn.pop.data.MasterData

// =====================================================================
// Warna tema SIPGN
// =====================================================================
private val BgDark       = Color(0xFF0F172A)
private val CardDark     = Color(0xFF1E293B)
private val BorderColor  = Color(0xFF334155)
private val AccentBlue   = Color(0xFF38BDF8)
private val AccentGreen  = Color(0xFF4ADE80)
private val AccentYellow = Color(0xFFFACC15)
private val TextMain     = Color(0xFFF8FAFC)
private val TextMuted    = Color(0xFF94A3B8)
private const val CREATOR_TIKTOK_URL = "https://www.tiktok.com/@maxlong_amal?_r=1&_t=ZS-9BzYcPxBvUr"

// =====================================================================
// MainActivity – Menu utama & pengaturan data SPPG
// (Tanpa izin Overlay / Aksesibilitas — aman untuk m-banking)
// =====================================================================
class MainActivity : ComponentActivity() {

    private var openMasterDataState by mutableStateOf(false)
    private var openDriversDialogState by mutableStateOf(false)
    private var openGiziSheetDialogState by mutableStateOf(false)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("state_open_master_data", openMasterDataState)
        outState.putBoolean("state_open_drivers", openDriversDialogState)
        outState.putBoolean("state_open_gizi_sheet", openGiziSheetDialogState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("open_master_data", false)) {
            openMasterDataState = true
        }
        if (intent.getBooleanExtra("open_drivers", false)) {
            openMasterDataState = false
            openDriversDialogState = true
        }
        if (intent.getBooleanExtra("open_gizi_sheet", false)) {
            openMasterDataState = false
            openGiziSheetDialogState = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        MasterData.ensureLoaded(this)
        openMasterDataState = savedInstanceState?.getBoolean("state_open_master_data", false) == true ||
            intent?.getBooleanExtra("open_master_data", false) == true
        openDriversDialogState = savedInstanceState?.getBoolean("state_open_drivers", false) == true ||
            intent?.getBooleanExtra("open_drivers", false) == true
        openGiziSheetDialogState = savedInstanceState?.getBoolean("state_open_gizi_sheet", false) == true ||
            intent?.getBooleanExtra("open_gizi_sheet", false) == true
        setContent {
            MaterialTheme {
                if (openMasterDataState) {
                    BackHandler { openMasterDataState = false }
                    MasterDataManagerScreen(onBack = { openMasterDataState = false })
                } else {
                    SipgnMainScreen(
                        onOpenBrowser = {
                            startActivity(Intent(this, BrowserActivity::class.java))
                        },
                        onOpenMasterData = {
                            openMasterDataState = true
                        },
                        showDriversDialog = openDriversDialogState,
                        onShowDriversDialogChange = { openDriversDialogState = it },
                        showGiziSheetDialog = openGiziSheetDialogState,
                        onShowGiziSheetDialogChange = { openGiziSheetDialogState = it }
                    )
                }
            }
        }
    }
}

// =====================================================================
// Composable Utama
// =====================================================================
@Composable
fun SipgnMainScreen(
    onOpenBrowser: () -> Unit,
    onOpenMasterData: () -> Unit,
    showDriversDialog: Boolean,
    onShowDriversDialogChange: (Boolean) -> Unit,
    showGiziSheetDialog: Boolean,
    onShowGiziSheetDialogChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var schoolsCount by remember { mutableIntStateOf(MasterData.schools.size) }
    var driverConfig by remember { mutableStateOf(MasterData.getDriverConfig(context)) }
    var giziSheetUrl by remember { mutableStateOf(MasterData.getGiziSheetUrl(context)) }
    var giziLocalName by remember { mutableStateOf(MasterData.getGiziLocalFileName(context)) }
    var giziSourceMode by remember { mutableStateOf(MasterData.getGiziSourceMode(context)) }

    fun refreshGiziState() {
        giziSheetUrl = MasterData.getGiziSheetUrl(context)
        giziLocalName = MasterData.getGiziLocalFileName(context)
        giziSourceMode = MasterData.getGiziSourceMode(context)
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        MasterData.ensureLoaded(context)
        schoolsCount = MasterData.schools.size
        driverConfig = MasterData.getDriverConfig(context)
        refreshGiziState()
        MasterData.onMasterDataChanged = {
            schoolsCount = MasterData.schools.size
        }
        MasterData.onDriverConfigChanged = {
            driverConfig = MasterData.getDriverConfig(context)
        }
        MasterData.onGiziSheetChanged = {
            refreshGiziState()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                MasterData.ensureLoaded(context)
                schoolsCount = MasterData.schools.size
                driverConfig = MasterData.getDriverConfig(context)
                refreshGiziState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            MasterData.onMasterDataChanged = null
            MasterData.onDriverConfigChanged = null
            MasterData.onGiziSheetChanged = null
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        containerColor = BgDark,
        contentWindowInsets = WindowInsets.safeDrawing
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
                    .widthIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // ---- Header ----
                SipgnHeader(sppgName = driverConfig.sppgName)

                // ---- Info Keamanan M-Banking ----
                SafeModeCard()

                // ---- Tombol Buka In-App Browser ----
                SipgnButton(
                    text = "🌐 Buka In-App Browser SIPGN (100% Otomatis)",
                    color = Color(0xFF0284C7),
                    onClick = onOpenBrowser
                )

                // ---- Tombol Menu Kelola Data PM / Sekolah / Posyandu ----
                SipgnButton(
                    text = "🏫 Kelola Data PM / Sekolah / Posyandu ($schoolsCount)",
                    color = Color(0xFF0D9488),
                    onClick = onOpenMasterData
                )

                // ---- Tombol Menu Atur SPPG, Armada & Driver ----
                SipgnButton(
                    text = "🛵 Atur SPPG, Armada (${driverConfig.armadas.size}) & Driver",
                    color = Color(0xFFD97706),
                    onClick = { onShowDriversDialogChange(true) }
                )

                // ---- Tombol Menu Atur Sumber Data Gizi (Google Sheets / Excel) ----
                val usingLocalGizi = giziSourceMode == MasterData.GIZI_SOURCE_LOCAL && giziLocalName.isNotBlank()
                val hasGizi = usingLocalGizi || giziSheetUrl.isNotBlank()
                SipgnButton(
                    text = when {
                        usingLocalGizi -> "📊 Data Gizi: Excel Lokal (✅ $giziLocalName)"
                        giziSheetUrl.isNotBlank() -> "📊 Data Gizi: Google Sheets (✅ Terpasang)"
                        else -> "📊 Atur Data Gizi (Sheets / Excel .xls/.xlsx)"
                    },
                    color = if (hasGizi) Color(0xFF15803D) else Color(0xFF7C3AED),
                    onClick = { onShowGiziSheetDialogChange(true) }
                )

                // ---- Backup & Restore Data SPPG (.json) ----
                BackupRestoreCard(
                    sppgName = driverConfig.sppgName,
                    onRestored = {
                        schoolsCount = MasterData.schools.size
                        driverConfig = MasterData.getDriverConfig(context)
                        refreshGiziState()
                    }
                )

                // ---- Panduan Penggunaan ----
                GuideCard()

                // ---- Info Master Data ----
                MasterDataInfoCard(
                    schoolsCount = schoolsCount,
                    driverConfig = driverConfig,
                    giziSheetUrl = giziSheetUrl,
                    giziLocalName = giziLocalName,
                    giziSourceMode = giziSourceMode,
                    onOpenMasterData = onOpenMasterData,
                    onOpenDrivers = { onShowDriversDialogChange(true) },
                    onOpenGiziSheet = { onShowGiziSheetDialogChange(true) }
                )

                // ---- Contact Error & Hubungi Pembuat ----
                SipgnCard {
                    Text(
                        "📩 Lapor Error / Hubungi Pembuat",
                        color = AccentBlue,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Jika terjadi error atau kendala pada aplikasi, silakan hubungi pembuat melalui akun TikTok:",
                        color = TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SipgnButton(
                        text = "🎵 Contact Error via TikTok (@maxlong_amal)",
                        color = Color(0xFFBE123C),
                        onClick = {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(CREATOR_TIKTOK_URL)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Tidak ada browser/aplikasi TikTok untuk membuka link.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }

                // ---- Info Pembuat Aplikasi ----
                Text(
                    text = "Create By Mr.RIAR",
                    color = TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                )

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showDriversDialog) {
        DriverManagerDialog(
            onDismiss = { onShowDriversDialogChange(false) },
            onSaved = {
                driverConfig = MasterData.getDriverConfig(context)
                onShowDriversDialogChange(false)
            }
        )
    }

    if (showGiziSheetDialog) {
        GiziSheetDialog(
            onDismiss = { onShowGiziSheetDialogChange(false) },
            onSaved = {
                refreshGiziState()
                onShowGiziSheetDialogChange(false)
            }
        )
    }
}

// =====================================================================
// Sub-components
// =====================================================================
@Composable
fun SipgnHeader(sppgName: String = "") {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "⚡",
            fontSize = 48.sp,
            textAlign = TextAlign.Center
        )
        Text(
            text = "SIPGN POP",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = AccentBlue,
            textAlign = TextAlign.Center
        )
        Text(
            text = "V.2.0 — Auto-Fill Browser (Semua SPPG)",
            fontSize = 11.sp,
            color = TextMuted,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = sppgName.ifBlank { "Otomasi SIPGN langsung di dalam In-App Browser" },
            fontSize = 12.sp,
            fontWeight = if (sppgName.isNotBlank()) FontWeight.Bold else FontWeight.Normal,
            color = if (sppgName.isNotBlank()) AccentGreen else TextMuted,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun SafeModeCard() {
    SipgnCard {
        Text(
            text = "SELAMAT MENGGUNAKAN PROJECT MR.RIAR",
            color = AccentGreen,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun BackupRestoreCard(
    sppgName: String,
    onRestored: () -> Unit
) {
    val context = LocalContext.current

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val json = MasterData.exportBackupJson(context)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("Tidak bisa menulis file.")
            Toast.makeText(context, "✅ Backup berhasil disimpan!", Toast.LENGTH_LONG).show()
        }.onFailure { err ->
            Toast.makeText(context, "❌ Gagal export backup: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("Tidak bisa membaca file.")
            MasterData.importBackupJson(context, json)
                .onSuccess { msg ->
                    onRestored()
                    Toast.makeText(context, "✅ $msg", Toast.LENGTH_LONG).show()
                }
                .onFailure { err ->
                    Toast.makeText(context, "❌ Gagal import backup: ${err.message}", Toast.LENGTH_LONG).show()
                }
        }.onFailure { err ->
            Toast.makeText(context, "❌ Gagal membuka file: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    SipgnCard {
        Text(
            text = "💾 Backup & Restore Data SPPG (.json)",
            color = AccentBlue,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Simpan atau pindahkan semua Data PM, Armada, Driver, & Link Gizi antar HP.",
            color = TextMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val safeName = sppgName.ifBlank { "SPPG" }.replace(Regex("[^A-Za-z0-9_-]"), "_")
                    exportLauncher.launch("SIPGN_BACKUP_${safeName}.json")
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 46.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("📤 Export", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Button(
                onClick = {
                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 46.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D9488)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("📥 Import", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun GuideCard() {
    SipgnCard {
        Text("📖 Cara Penggunaan", color = AccentBlue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(modifier = Modifier.height(8.dp))
        listOf(
            "1. Isi Data PM, Armada/Driver, & Link Google Sheets Gizi di atas",
            "2. Tekan 'Buka In-App Browser SIPGN'",
            "3. Login & buka menu Tugas Pengiriman di SIPGN",
            "4. Klik Lokasi Tujuan (PM) → porsi, driver & plat terisi otomatis!",
            "5. Tekan tombol ⚡ di dalam browser untuk menu Presensi, Tugas Pengiriman, Pengambilan, Gizi & Rekap ✅",
            "6. Tekan '🏠 Home' di atas tengah browser untuk kembali ke menu ini",
            "",
            "💡 Tombol ⚡ bisa digeser ke mana saja di layar browser."
        ).forEach { line ->
            Text(text = line, color = if (line.startsWith("💡")) AccentYellow else TextMain, fontSize = 11.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
fun MasterDataInfoCard(
    schoolsCount: Int,
    driverConfig: DriverConfig,
    giziSheetUrl: String,
    giziLocalName: String,
    giziSourceMode: String,
    onOpenMasterData: () -> Unit,
    onOpenDrivers: () -> Unit,
    onOpenGiziSheet: () -> Unit
) {
    SipgnCard {
        val headerTitle = if (driverConfig.sppgName.isNotBlank()) {
            "📊 Data ${driverConfig.sppgName}"
        } else {
            "📊 Pengaturan Data SPPG"
        }
        Text(headerTitle, color = AccentBlue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(modifier = Modifier.height(6.dp))
        val armadaColors = listOf(AccentBlue, AccentYellow, AccentGreen, Color(0xFFC084FC), Color(0xFFFB923C))
        driverConfig.armadas.forEachIndexed { idx, armada ->
            val drivers = armada.driverSummary().ifBlank { "Driver belum diisi" }
            val plat = armada.plat.ifBlank { "Plat belum diisi" }
            Text(
                "• ${armada.label} ($drivers) — $plat",
                color = armadaColors[idx % armadaColors.size],
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            if (schoolsCount > 0) "Total $schoolsCount PM (Sekolah & Posyandu) aktif"
            else "Belum ada data PM — tambahkan Sekolah / Posyandu SPPG Anda",
            color = if (schoolsCount > 0) AccentGreen else TextMuted,
            fontSize = 10.5.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        val usingLocal = giziSourceMode == MasterData.GIZI_SOURCE_LOCAL && giziLocalName.isNotBlank()
        Text(
            when {
                usingLocal -> "✅ Sumber Gizi aktif: File Excel ($giziLocalName)"
                giziSheetUrl.isNotBlank() -> "✅ Sumber Gizi aktif: Google Sheets"
                else -> "⚠️ Data Gizi belum diatur (mendukung Google Sheets, .xls, .xlsx, .csv)"
            },
            color = if (usingLocal || giziSheetUrl.isNotBlank()) AccentGreen else AccentYellow,
            fontSize = 10.5.sp,
            lineHeight = 15.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        SipgnButton(
            text = "✏️ Tambah / Edit Data PM",
            color = Color(0xFF334155),
            onClick = onOpenMasterData
        )
        Spacer(modifier = Modifier.height(6.dp))
        SipgnButton(
            text = "🛵 Atur Armada, Plat & Driver",
            color = Color(0xFF334155),
            onClick = onOpenDrivers
        )
        Spacer(modifier = Modifier.height(6.dp))
        SipgnButton(
            text = "📊 Atur Data Gizi (Sheets / Excel)",
            color = Color(0xFF334155),
            onClick = onOpenGiziSheet
        )
    }
}

// =====================================================================
// Shared UI Primitives
// =====================================================================
@Composable
fun SipgnCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CardDark, RoundedCornerShape(10.dp))
            .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
            .padding(14.dp),
        content = content
    )
}

@Composable
fun SipgnButton(text: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color),
        shape = RoundedCornerShape(10.dp)
    ) {
        Text(
            text = text,
            color = TextMain,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}
