package com.sipgn.pop

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.*
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.sipgn.pop.data.GiziRepository
import com.sipgn.pop.data.MasterData
import com.sipgn.pop.data.MissingSheetUrlException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class BrowserActivity : ComponentActivity() {

    lateinit var webView: WebView
    private lateinit var prefs: SharedPreferences

    private class MaxHeightScrollView(context: Context) : ScrollView(context) {
        var maxHeightPx: Int = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cappedSpec = if (maxHeightPx > 0) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, cappedSpec)
        }
    }

    // Internal menu views (pengganti OverlayService popup — tanpa izin Overlay & aman untuk m-banking)
    private var contentContainer: FrameLayout? = null
    private var fabButton: TextView? = null
    private var dimBackdrop: View? = null
    private var panelScrollView: MaxHeightScrollView? = null
    private var detectedSchoolLabel: TextView? = null
    private var statusText: TextView? = null
    private var previewContainer: LinearLayout? = null
    private var giziDateLabel: TextView? = null
    private var giziButton: TextView? = null
    private var presensiEmptyLabel: TextView? = null
    private var presensiGrid: GridLayout? = null
    private val driverCheckboxes = mutableListOf<Pair<String, CheckBox>>()
    private var isPanelVisible = false

    private enum class PendingPhotoMode {
        FILE_CHOOSER,
        GET_USER_MEDIA
    }

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPhotoMode: PendingPhotoMode? = null
    private var pendingGetUserMediaId: String? = null
    private var cameraOutputUri: Uri? = null
    private var cameraOutputFile: File? = null
    private var activePhotoDialog: AlertDialog? = null
    private var pendingCameraPermissionAction: (() -> Unit)? = null

    private val cameraTakePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val callback = filePathCallback
        val rawUri = cameraOutputUri
        val rawFile = cameraOutputFile
        filePathCallback = null
        cameraOutputUri = null
        cameraOutputFile = null
        pendingPhotoMode = null

        if (callback == null) return@registerForActivityResult

        if (!success || rawUri == null) {
            runCatching { rawFile?.delete() }
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val optimizedUri = processUriToCacheUri(rawUri) ?: rawUri
            if (optimizedUri != rawUri) {
                runCatching { rawFile?.delete() }
            }
            withContext(Dispatchers.Main) {
                callback.onReceiveValue(arrayOf(optimizedUri))
                scheduleMediaLayoutConstrain()
            }
        }
    }

    private val directGalleryPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val mode = pendingPhotoMode
        val callback = filePathCallback
        val requestId = pendingGetUserMediaId
        pendingPhotoMode = null
        filePathCallback = null
        pendingGetUserMediaId = null

        val uris = extractUrisFromIntent(result.resultCode, result.data)
        if (uris.isEmpty()) {
            when (mode) {
                PendingPhotoMode.FILE_CHOOSER -> callback?.onReceiveValue(null)
                PendingPhotoMode.GET_USER_MEDIA -> if (requestId != null) cancelJsPhotoRequest(requestId)
                null -> Unit
            }
            return@registerForActivityResult
        }

        when (mode) {
            PendingPhotoMode.FILE_CHOOSER -> {
                if (callback == null) return@registerForActivityResult
                lifecycleScope.launch(Dispatchers.IO) {
                    val processed = uris.mapNotNull { processUriToCacheUri(it) }
                    withContext(Dispatchers.Main) {
                        if (processed.isNotEmpty()) {
                            callback.onReceiveValue(processed.toTypedArray())
                            scheduleMediaLayoutConstrain()
                        } else {
                            Toast.makeText(
                                this@BrowserActivity,
                                "Gagal membaca foto yang dipilih.",
                                Toast.LENGTH_SHORT
                            ).show()
                            callback.onReceiveValue(null)
                        }
                    }
                }
            }

            PendingPhotoMode.GET_USER_MEDIA -> {
                if (requestId == null) return@registerForActivityResult
                lifecycleScope.launch(Dispatchers.IO) {
                    val encoded = processUriToDataUrl(uris.first())
                    withContext(Dispatchers.Main) {
                        if (encoded != null) {
                            resolveJsGalleryStream(requestId, encoded.first, encoded.second)
                        } else {
                            Toast.makeText(
                                this@BrowserActivity,
                                "Gagal membaca foto yang dipilih.",
                                Toast.LENGTH_SHORT
                            ).show()
                            cancelJsPhotoRequest(requestId)
                        }
                    }
                }
            }

            null -> Unit
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingCameraPermissionAction
        pendingCameraPermissionAction = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(this, "Izin kamera ditolak.", Toast.LENGTH_SHORT).show()
            cancelPendingPhotoRequest()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    companion object {
        private const val KEY_GIZI_MANUAL_DATE = "sipgn_gizi_manual_date"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private inner class PhotoBridge {
        @JavascriptInterface
        fun requestPhotoChoice(requestId: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    cancelJsPhotoRequest(requestId)
                    return@runOnUiThread
                }
                // Batalkan request sebelumnya jika ada yang menggantung
                cancelPendingPhotoRequest()
                pendingPhotoMode = PendingPhotoMode.GET_USER_MEDIA
                pendingGetUserMediaId = requestId
                showPhotoSourceDialog(
                    allowMultiple = false,
                    mode = PendingPhotoMode.GET_USER_MEDIA,
                    requestId = requestId
                )
            }
        }
    }

    private inner class DistribusiBridge {
        @JavascriptInterface
        fun getMasterPayload(): String {
            MasterData.ensureLoaded(this@BrowserActivity)
            val schoolsArr = JSONArray()
            MasterData.getExpandedSchools().forEach { s ->
                schoolsArr.put(
                    JSONObject().apply {
                        put("nama", s.nama)
                        put("kecil", s.kecil)
                        put("besar", s.besar)
                        put("armada", s.armada)
                        put("plat", MasterData.resolvePlat(s, prefs))
                    }
                )
            }
            val cfg = MasterData.getDriverConfig(prefs)
            val driversObj = JSONObject()
            cfg.armadas.forEach { armada ->
                driversObj.put(armada.id, MasterData.getActiveDriver(armada.id, prefs))
            }
            return JSONObject().apply {
                put("schools", schoolsArr)
                put("drivers", driversObj)
            }.toString()
        }

        @JavascriptInterface
        fun onAutoFilled(schoolName: String, summary: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                MasterData.markSchoolSentByName(this@BrowserActivity, schoolName)
                val warnings = mutableListOf<String>()
                if (!summary.contains("Kurir:")) warnings.add("driver belum terisi")
                if (summary.contains("B:0") && summary.contains("K:0")) warnings.add("porsi 0")
                val warnSuffix = if (warnings.isNotEmpty()) "\n⚠️ Cek: ${warnings.joinToString(", ")}" else ""
                val msg = if (summary.isNotBlank()) "✅ Auto-isi: $schoolName\n$summary$warnSuffix" else "✅ Auto-isi: $schoolName$warnSuffix"
                Toast.makeText(this@BrowserActivity, msg, if (warnings.isNotEmpty()) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
                updateDetectedLabel(schoolName, msg)
            }
        }

        @JavascriptInterface
        fun onSchoolUnmatched(rawName: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val msg = "ℹ️ \"$rawName\" belum terdaftar di Data PM"
                Toast.makeText(this@BrowserActivity, msg, Toast.LENGTH_SHORT).show()
                updateDetectedLabel(null, msg)
            }
        }

        @JavascriptInterface
        fun onSelectionCleared() {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateDetectedLabel(null, "")
            }
        }
    }

    private fun scheduleMediaLayoutConstrain() {
        if (!::webView.isInitialized) return
        val js = "window.__sipgnConstrainMediaLayout && window.__sipgnConstrainMediaLayout();"
        webView.postDelayed({ if (::webView.isInitialized) webView.evaluateJavascript(js, null) }, 250)
        webView.postDelayed({ if (::webView.isInitialized) webView.evaluateJavascript(js, null) }, 800)
    }

    private fun extractUrisFromIntent(resultCode: Int, data: Intent?): List<Uri> {
        if (resultCode != RESULT_OK || data == null) return emptyList()
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        return uris
    }

    private fun showPhotoSourceDialog(
        allowMultiple: Boolean,
        mode: PendingPhotoMode,
        requestId: String?
    ) {
        activePhotoDialog?.dismiss()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(20), dpToPx(20), dpToPx(20), dpToPx(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(16).toFloat()
                setColor(Color.parseColor("#1E293B"))
                setStroke(dpToPx(1), Color.parseColor("#334155"))
            }
        }

        card.addView(TextView(this).apply {
            text = "📸 Pilih Sumber Foto"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToPx(6) }
        })

        card.addView(TextView(this).apply {
            text = "Foto akan langsung dimasukkan ke form web SIPGN."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToPx(14) }
        })

        var handled = false
        lateinit var dialog: AlertDialog

        fun makeOptionButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dpToPx(52)
                setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(10).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(10) }
                setOnClickListener {
                    if (handled) return@setOnClickListener
                    handled = true
                    dialog.dismiss()
                    onClick()
                }
            }
        }

        card.addView(makeOptionButton("📷 Kamera", "#0284C7") {
            ensureCameraPermissionThen {
                when (mode) {
                    PendingPhotoMode.FILE_CHOOSER -> launchSystemCameraForFileChooser()
                    PendingPhotoMode.GET_USER_MEDIA -> {
                        pendingPhotoMode = null
                        pendingGetUserMediaId = null
                        if (requestId != null) resolveJsLiveCamera(requestId)
                    }
                }
            }
        })

        card.addView(makeOptionButton("🖼️ Galeri", "#0D9488") {
            launchDirectGalleryPicker(allowMultiple)
        })

        card.addView(makeOptionButton("Batal", "#334155") {
            cancelPendingPhotoRequest()
        })

        dialog = AlertDialog.Builder(this)
            .setView(card)
            .setCancelable(true)
            .setOnCancelListener {
                if (!handled) {
                    handled = true
                    cancelPendingPhotoRequest()
                }
            }
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setOnDismissListener {
            if (activePhotoDialog === dialog) {
                activePhotoDialog = null
            }
        }
        activePhotoDialog = dialog
        dialog.show()
    }

    private fun ensureCameraPermissionThen(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingCameraPermissionAction = action
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchSystemCameraForFileChooser() {
        try {
            val photosDir = File(cacheDir, "sipgn_photos").apply { mkdirs() }
            val outFile = File(photosDir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                outFile
            )
            cameraOutputFile = outFile
            cameraOutputUri = uri
            cameraTakePictureLauncher.launch(uri)
        } catch (_: Exception) {
            Toast.makeText(this, "Tidak dapat membuka kamera perangkat.", Toast.LENGTH_SHORT).show()
            cancelPendingPhotoRequest()
        }
    }

    private fun launchDirectGalleryPicker(allowMultiple: Boolean) {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            directGalleryPickerLauncher.launch(Intent.createChooser(intent, "Pilih Foto dari Galeri"))
        } catch (_: Exception) {
            Toast.makeText(this, "Tidak dapat membuka galeri perangkat.", Toast.LENGTH_SHORT).show()
            cancelPendingPhotoRequest()
        }
    }

    private fun cancelPendingPhotoRequest() {
        val mode = pendingPhotoMode
        val callback = filePathCallback
        val requestId = pendingGetUserMediaId
        pendingPhotoMode = null
        filePathCallback = null
        pendingGetUserMediaId = null
        cameraOutputUri = null
        cameraOutputFile?.let { runCatching { it.delete() } }
        cameraOutputFile = null

        when (mode) {
            PendingPhotoMode.FILE_CHOOSER -> callback?.onReceiveValue(null)
            PendingPhotoMode.GET_USER_MEDIA -> if (requestId != null) cancelJsPhotoRequest(requestId)
            null -> callback?.onReceiveValue(null)
        }
    }

    private fun resolveJsLiveCamera(requestId: String) {
        if (!::webView.isInitialized) return
        val qId = JSONObject.quote(requestId)
        webView.evaluateJavascript(
            "window.__sipgnResolveLiveCamera && window.__sipgnResolveLiveCamera($qId);",
            null
        )
    }

    private fun resolveJsGalleryStream(requestId: String, dataUrl: String, fileName: String) {
        if (!::webView.isInitialized) return
        val qId = JSONObject.quote(requestId)
        val qData = JSONObject.quote(dataUrl)
        val qName = JSONObject.quote(fileName)
        webView.evaluateJavascript(
            "window.__sipgnResolveGalleryStream && window.__sipgnResolveGalleryStream($qId, $qData, $qName);",
            null
        )
    }

    private fun cancelJsPhotoRequest(requestId: String) {
        if (!::webView.isInitialized) return
        val qId = JSONObject.quote(requestId)
        webView.evaluateJavascript(
            "window.__sipgnCancelPhotoRequest && window.__sipgnCancelPhotoRequest($qId);",
            null
        )
    }

    private fun decodeNormalizedJpeg(uri: Uri): Pair<ByteArray, String>? {
        return try {
            var orientation = ExifInterface.ORIENTATION_NORMAL
            contentResolver.openInputStream(uri)?.use { exifStream ->
                orientation = ExifInterface(exifStream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            val maxRaw = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxRaw / sampleSize > 1600) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            var bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            }
            if (!matrix.isIdentity) {
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated != bitmap) bitmap.recycle()
                bitmap = rotated
            }

            val maxDim = 1280
            if (bitmap.width > maxDim || bitmap.height > maxDim) {
                val ratio = minOf(maxDim.toFloat() / bitmap.width, maxDim.toFloat() / bitmap.height)
                val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
                if (scaled != bitmap) bitmap.recycle()
                bitmap = scaled
            }

            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            bitmap.recycle()

            val fileName = resolveDisplayName(uri)
            Pair(baos.toByteArray(), fileName)
        } catch (_: Exception) {
            null
        }
    }

    private fun processUriToCacheUri(uri: Uri): Uri? {
        val (jpegBytes, _) = decodeNormalizedJpeg(uri) ?: return null
        return try {
            val photosDir = File(cacheDir, "sipgn_photos").apply { mkdirs() }
            val outFile = File(photosDir, "direct_${System.currentTimeMillis()}_${(Math.random() * 100000).toInt()}.jpg")
            FileOutputStream(outFile).use { it.write(jpegBytes) }
            FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
        } catch (_: Exception) {
            null
        }
    }

    private fun processUriToDataUrl(uri: Uri): Pair<String, String>? {
        val (jpegBytes, fileName) = decodeNormalizedJpeg(uri) ?: return null
        val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        return Pair("data:image/jpeg;base64,$base64", fileName)
    }

    private fun resolveDisplayName(uri: Uri): String {
        var name: String? = null
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = cursor.getString(idx)
                }
            }
        }
        val raw = name ?: uri.lastPathSegment ?: "foto_${System.currentTimeMillis()}.jpg"
        val clean = raw.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (clean.endsWith(".jpg", ignoreCase = true) || clean.endsWith(".jpeg", ignoreCase = true)) {
            clean
        } else {
            "$clean.jpg"
        }
    }

    private fun injectPhotoHooks() {
        val hookJs = """
            (function() {
                // Pastikan preview kamera / foto portrait tidak memenuhi layar dan tidak menutupi tombol Ambil Foto
                function ensureMediaFitStyle() {
                    if (document.getElementById('__sipgn_media_fit_style')) return;
                    const style = document.createElement('style');
                    style.id = '__sipgn_media_fit_style';
                    style.textContent = `
                        video:not([controls]) {
                            max-height: 50vh !important;
                            max-height: 50dvh !important;
                            max-width: 100% !important;
                            width: auto !important;
                            height: auto !important;
                            min-height: 0 !important;
                            object-fit: contain !important;
                            background: #000 !important;
                            display: block !important;
                            margin-left: auto !important;
                            margin-right: auto !important;
                            pointer-events: none !important;
                        }
                        [role="dialog"], [aria-modal="true"] {
                            max-height: 92vh !important;
                            max-height: 92dvh !important;
                            overflow-y: auto !important;
                            -webkit-overflow-scrolling: touch !important;
                        }
                        [role="dialog"] img, [aria-modal="true"] img {
                            max-height: 50vh !important;
                            max-height: 50dvh !important;
                            width: auto !important;
                            max-width: 100% !important;
                            height: auto !important;
                            object-fit: contain !important;
                            margin-left: auto !important;
                            margin-right: auto !important;
                        }
                    `;
                    (document.head || document.documentElement).appendChild(style);
                }

                const actionKeywords = /ambil\s*foto|jepret|capture|gunakan\s*foto|simpan|upload|ulangi|retake|kirim|batal|tutup|selesai/i;

                function fixModalContainer(mediaEl) {
                    let node = mediaEl.parentElement;
                    for (let i = 0; i < 6 && node && node !== document.body && node !== document.documentElement; i++) {
                        const cs = window.getComputedStyle(node);
                        const rect = node.getBoundingClientRect();
                        const isOverlayLike = cs.position === 'fixed' || cs.position === 'absolute' ||
                            node.getAttribute('role') === 'dialog' || node.getAttribute('aria-modal') === 'true';

                        if (isOverlayLike || rect.height > window.innerHeight * 0.85) {
                            if (cs.overflowY === 'hidden' || cs.overflowY === 'clip' || cs.overflow === 'hidden') {
                                node.style.setProperty('overflow-y', 'auto', 'important');
                                node.style.setProperty('-webkit-overflow-scrolling', 'touch', 'important');
                            }
                            if (isOverlayLike) {
                                node.style.setProperty('max-height', '100dvh', 'important');
                                node.style.setProperty('max-height', '100vh', 'important');
                                const buttons = node.querySelectorAll('button, [role="button"]');
                                buttons.forEach(function(btn) {
                                    const bcs = window.getComputedStyle(btn);
                                    if (bcs.position === 'static') {
                                        btn.style.setProperty('position', 'relative', 'important');
                                    }
                                    const z = parseInt(bcs.zIndex, 10);
                                    if (isNaN(z) || z < 20) {
                                        btn.style.setProperty('z-index', '20', 'important');
                                    }
                                });
                            }
                        }
                        if (cs.display === 'flex' && cs.flexDirection === 'column' && cs.minHeight !== '0px') {
                            node.style.setProperty('min-height', '0', 'important');
                        }
                        node = node.parentElement;
                    }
                }

                window.__sipgnConstrainMediaLayout = function() {
                    ensureMediaFitStyle();
                    const videos = document.querySelectorAll('video:not([controls])');
                    videos.forEach(function(v) {
                        v.style.setProperty('max-height', '50vh', 'important');
                        v.style.setProperty('max-height', '50dvh', 'important');
                        v.style.setProperty('max-width', '100%', 'important');
                        v.style.setProperty('width', 'auto', 'important');
                        v.style.setProperty('height', 'auto', 'important');
                        v.style.setProperty('min-height', '0', 'important');
                        v.style.setProperty('object-fit', 'contain', 'important');
                        v.style.setProperty('display', 'block', 'important');
                        v.style.setProperty('margin-left', 'auto', 'important');
                        v.style.setProperty('margin-right', 'auto', 'important');
                        v.style.setProperty('pointer-events', 'none', 'important');
                        fixModalContainer(v);
                    });

                    // Batasi juga preview <img> portrait di dalam modal overlay (fixed) agar tombol di bawah tetap bisa diklik
                    const vh = window.innerHeight || 720;
                    const imgs = document.querySelectorAll('img');
                    imgs.forEach(function(img) {
                        if (!img.naturalWidth || !img.naturalHeight) return;
                        if (img.naturalHeight <= img.naturalWidth) return;
                        const rect = img.getBoundingClientRect();
                        if (rect.height < vh * 0.55) return;
                        let ancestor = img.parentElement;
                        let inModal = false;
                        for (let i = 0; i < 6 && ancestor && ancestor !== document.body; i++) {
                            const cs = window.getComputedStyle(ancestor);
                            const isFixedOrDialog = cs.position === 'fixed' ||
                                ancestor.getAttribute('role') === 'dialog' ||
                                ancestor.getAttribute('aria-modal') === 'true';
                            if (isFixedOrDialog && actionKeywords.test(ancestor.innerText || '')) {
                                inModal = true;
                                break;
                            }
                            ancestor = ancestor.parentElement;
                        }
                        if (inModal) {
                            img.style.setProperty('max-height', '50vh', 'important');
                            img.style.setProperty('max-height', '50dvh', 'important');
                            img.style.setProperty('max-width', '100%', 'important');
                            img.style.setProperty('width', 'auto', 'important');
                            img.style.setProperty('height', 'auto', 'important');
                            img.style.setProperty('object-fit', 'contain', 'important');
                            img.style.setProperty('margin-left', 'auto', 'important');
                            img.style.setProperty('margin-right', 'auto', 'important');
                            fixModalContainer(img);
                        }
                    });
                };

                ensureMediaFitStyle();
                window.__sipgnConstrainMediaLayout();

                if (window.__sipgnPhotoHooked) return;
                window.__sipgnPhotoHooked = true;
                window.__sipgnPendingMediaRequests = window.__sipgnPendingMediaRequests || {};
                let reqSeq = 1;

                // Observer ringan agar modal kamera / preview portrait baru langsung dirapikan
                let constrainTimer = null;
                try {
                    const obs = new MutationObserver(function() {
                        if (constrainTimer) return;
                        constrainTimer = setTimeout(function() {
                            constrainTimer = null;
                            window.__sipgnConstrainMediaLayout();
                        }, 100);
                    });
                    obs.observe(document.documentElement, { childList: true, subtree: true });
                } catch (e) {}

                window.__sipgnResolveLiveCamera = function(requestId) {
                    const entry = window.__sipgnPendingMediaRequests[requestId];
                    if (!entry) return;
                    delete window.__sipgnPendingMediaRequests[requestId];
                    entry.origGetUserMedia(entry.constraints).then(function(stream) {
                        setTimeout(window.__sipgnConstrainMediaLayout, 150);
                        setTimeout(window.__sipgnConstrainMediaLayout, 600);
                        entry.resolve(stream);
                    }, entry.reject);
                };

                window.__sipgnCancelPhotoRequest = function(requestId) {
                    const entry = window.__sipgnPendingMediaRequests[requestId];
                    if (!entry) return;
                    delete window.__sipgnPendingMediaRequests[requestId];
                    try {
                        entry.reject(new DOMException('Pemilihan foto dibatalkan.', 'NotAllowedError'));
                    } catch (e) {
                        entry.reject(new Error('Pemilihan foto dibatalkan.'));
                    }
                };

                window.__sipgnResolveGalleryStream = function(requestId, dataUrl, fileName) {
                    const entry = window.__sipgnPendingMediaRequests[requestId];
                    if (!entry) return;
                    delete window.__sipgnPendingMediaRequests[requestId];

                    const img = new Image();
                    img.onload = function() {
                        try {
                            const canvas = document.createElement('canvas');
                            let w = img.naturalWidth || 1280;
                            let h = img.naturalHeight || 960;
                            const maxDim = 1280;
                            if (w > maxDim || h > maxDim) {
                                if (w >= h) { h = Math.round(h * maxDim / w); w = maxDim; }
                                else { w = Math.round(w * maxDim / h); h = maxDim; }
                            }
                            canvas.width = w;
                            canvas.height = h;
                            const ctx = canvas.getContext('2d');
                            ctx.drawImage(img, 0, 0, w, h);

                            const stream = canvas.captureStream(15);
                            const timer = setInterval(function() {
                                if (!stream.active) {
                                    clearInterval(timer);
                                    return;
                                }
                                ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
                                window.__sipgnConstrainMediaLayout();
                            }, 250);

                            stream.getTracks().forEach(function(track) {
                                const origStop = track.stop.bind(track);
                                track.stop = function() {
                                    clearInterval(timer);
                                    origStop();
                                };
                                if (track.kind === 'video') {
                                    const origGetSettings = track.getSettings ? track.getSettings.bind(track) : function() { return {}; };
                                    track.getSettings = function() {
                                        return Object.assign({}, origGetSettings(), { width: w, height: h, facingMode: 'environment' });
                                    };
                                }
                            });
                            window.__sipgnConstrainMediaLayout();
                            setTimeout(window.__sipgnConstrainMediaLayout, 150);
                            setTimeout(window.__sipgnConstrainMediaLayout, 500);
                            entry.resolve(stream);
                        } catch (err) {
                            entry.origGetUserMedia(entry.constraints).then(entry.resolve, entry.reject);
                        }
                    };
                    img.onerror = function() {
                        try {
                            entry.reject(new DOMException('Gagal memuat gambar galeri.', 'NotReadableError'));
                        } catch (e) {
                            entry.reject(new Error('Gagal memuat gambar galeri.'));
                        }
                    };
                    img.src = dataUrl;
                };

                // Hook WebRTC getUserMedia: setiap web membuka kamera, tampilkan pilihan Kamera / Galeri langsung
                if (navigator.mediaDevices && navigator.mediaDevices.getUserMedia) {
                    const origGetUserMedia = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
                    navigator.mediaDevices.getUserMedia = function(constraints) {
                        if (constraints && constraints.video && window.SipgnPhotoBridge && window.SipgnPhotoBridge.requestPhotoChoice) {
                            return new Promise(function(resolve, reject) {
                                const requestId = 'req_' + (reqSeq++) + '_' + Date.now();
                                window.__sipgnPendingMediaRequests[requestId] = {
                                    constraints: constraints,
                                    resolve: resolve,
                                    reject: reject,
                                    origGetUserMedia: origGetUserMedia
                                };
                                try {
                                    window.SipgnPhotoBridge.requestPhotoChoice(requestId);
                                } catch (e) {
                                    delete window.__sipgnPendingMediaRequests[requestId];
                                    origGetUserMedia(constraints).then(resolve, reject);
                                }
                            });
                        }
                        return origGetUserMedia(constraints);
                    };
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(hookJs, null)
    }

    private fun injectAutoDistribusiHook() {
        val hookJs = """
            (function() {
                if (window.__sipgnAutoDistribusiHooked) {
                    if (window.__sipgnCheckSelectedKpm) window.__sipgnCheckSelectedKpm(0);
                    return;
                }
                window.__sipgnAutoDistribusiHooked = true;

                let lastHandledRawKey = null;
                let lastFilledOk = false;
                let debounceTimer = null;
                let retryTimer = null;

                function cleanText(raw) {
                    return (raw || '')
                        .toUpperCase()
                        .replace(/KAB\.?\s*[A-Z]+/g, '')
                        .replace(/[^A-Z0-9]/g, '');
                }

                function getTrailingDigits(clean) {
                    const m = (clean || '').match(/(\d+)$/);
                    return m ? m[1] : '';
                }

                function getMasterPayload() {
                    if (!window.SipgnDataBridge || !window.SipgnDataBridge.getMasterPayload) return null;
                    try {
                        return JSON.parse(window.SipgnDataBridge.getMasterPayload());
                    } catch (e) {
                        return null;
                    }
                }

                function findMatchingSchool(rawText, schools) {
                    const cleanRaw = cleanText(rawText);
                    if (cleanRaw.length < 3 || !Array.isArray(schools) || schools.length === 0) return null;

                    const prepared = schools
                        .map(item => ({ item, clean: cleanText(item.nama) }))
                        .filter(entry => entry.clean.length >= 3)
                        .sort((a, b) => b.clean.length - a.clean.length);

                    // 1. Exact match
                    const exact = prepared.find(e => e.clean === cleanRaw);
                    if (exact) return exact.item;

                    const rawNum = getTrailingDigits(cleanRaw);

                    // 2. Selected text contains registered name (longest first, hindari bentrok nomor)
                    const contained = prepared.find(e => {
                        if (e.clean.length < 4) return false;
                        if (!cleanRaw.includes(e.clean)) return false;
                        const itemNum = getTrailingDigits(e.clean);
                        if (rawNum && itemNum && rawNum !== itemNum) return false;
                        return true;
                    });
                    if (contained) return contained.item;

                    // 3. Registered name contains selected text (fuzzy)
                    if (cleanRaw.length >= 6) {
                        const fuzzy = prepared.find(e => {
                            if (!e.clean.includes(cleanRaw)) return false;
                            const itemNum = getTrailingDigits(e.clean);
                            if (rawNum && itemNum && rawNum !== itemNum) return false;
                            return true;
                        });
                        if (fuzzy) return fuzzy.item;
                    }
                    return null;
                }

                function getSelectedKpmRawName() {
                    const allLeafs = document.querySelectorAll('p, span, div, small, strong, label');
                    let terpilihEl = null;
                    for (let i = 0; i < allLeafs.length; i++) {
                        const el = allLeafs[i];
                        if (el.children.length > 0) continue;
                        const txt = (el.textContent || '').trim().toLowerCase();
                        if (txt.includes('terpilih dari daftar kpm')) {
                            terpilihEl = el;
                            break;
                        }
                    }
                    if (!terpilihEl) return null;

                    let card = terpilihEl.parentElement;
                    for (let depth = 0; depth < 3 && card && card !== document.body; depth++) {
                        const rawLines = (card.innerText || '')
                            .split('\n')
                            .map(s => s.trim())
                            .filter(s => {
                                const l = s.toLowerCase();
                                return s.length >= 2 &&
                                    !l.includes('terpilih dari daftar kpm') &&
                                    l !== 'hapus' &&
                                    l !== 'remove';
                            });
                        if (rawLines.length > 0) {
                            return rawLines[0];
                        }
                        card = card.parentElement;
                    }
                    return null;
                }

                function isVisibleEditableInput(inp) {
                    if (!inp || inp.disabled || inp.readOnly) return false;
                    const type = (inp.type || 'text').toLowerCase();
                    if (['checkbox', 'radio', 'file', 'hidden', 'search', 'button', 'submit', 'reset'].includes(type)) return false;
                    const ph = (inp.placeholder || '').trim().toLowerCase();
                    if (ph.startsWith('cari ') || ph.includes('cari nama kpm')) return false;
                    const style = window.getComputedStyle(inp);
                    if (style.display === 'none' || style.visibility === 'hidden') return false;
                    return inp.getClientRects().length > 0;
                }

                function setVal(inp, val) {
                    if (!inp) return false;
                    const strVal = String(val);
                    const proto = inp instanceof HTMLTextAreaElement
                        ? window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement.prototype;
                    const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                    if (setter) setter.call(inp, strVal);
                    else inp.value = strVal;
                    inp.dispatchEvent(new Event('input', { bubbles: true }));
                    inp.dispatchEvent(new Event('change', { bubbles: true }));
                    inp.dispatchEvent(new Event('blur', { bubbles: true }));
                    return true;
                }

                function findInputByAttr(inputs, used, regex) {
                    for (const inp of inputs) {
                        if (used.has(inp)) continue;
                        const haystack = [
                            inp.placeholder || '',
                            inp.name || '',
                            inp.id || '',
                            inp.getAttribute('aria-label') || ''
                        ].join(' ').toLowerCase();
                        if (regex.test(haystack)) return inp;
                    }
                    return null;
                }

                function findInputNearLabel(labelRegex, used) {
                    const els = document.querySelectorAll('label, span, p, div, h1, h2, h3, h4');
                    for (const el of els) {
                        const txt = (el.innerText || el.textContent || '').trim();
                        if (!txt || txt.length > 65 || !labelRegex.test(txt)) continue;
                        // Hindari container besar
                        if (el.children.length > 3 && el.tagName !== 'LABEL') continue;

                        if (el.tagName === 'LABEL' && el.htmlFor) {
                            const byFor = document.getElementById(el.htmlFor);
                            if (byFor && !used.has(byFor) && isVisibleEditableInput(byFor)) return byFor;
                        }

                        let parent = el.parentElement;
                        for (let i = 0; i < 4 && parent && parent !== document.body; i++) {
                            const candidates = Array.from(parent.querySelectorAll('input, textarea'))
                                .filter(inp => !used.has(inp) && isVisibleEditableInput(inp));
                            if (candidates.length === 1) return candidates[0];
                            if (candidates.length > 1 && i === 0) return candidates[0];
                            parent = parent.parentElement;
                        }
                    }
                    return null;
                }

                function checkKurirCheckbox() {
                    const checkboxes = Array.from(document.querySelectorAll('input[type="checkbox"]'));
                    const target = checkboxes.find(cb => {
                        let node = cb.parentElement;
                        for (let i = 0; i < 3 && node && node !== document.body; i++) {
                            const txt = (node.innerText || '').toLowerCase();
                            if (/kurir\s*mbg|aplikasi\s*kurir|kirim\s*tugas/.test(txt)) return true;
                            node = node.parentElement;
                        }
                        return false;
                    });
                    if (target && !target.checked) {
                        target.click();
                        if (!target.checked) {
                            target.checked = true;
                            target.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                        return true;
                    }
                    return false;
                }

                function isTugasPengirimanPage() {
                    const text = (document.body ? document.body.innerText : '').toLowerCase();
                    return text.includes('lokasi tujuan') ||
                        text.includes('penugasan distribusi') ||
                        text.includes('tugas pengiriman') ||
                        text.includes('terpilih dari daftar kpm');
                }

                function fillDistribusi(matched, driverName) {
                    const allInputs = Array.from(document.querySelectorAll('input, textarea'))
                        .filter(isVisibleEditableInput);
                    const used = new Set();
                    let filled = 0;
                    const parts = [];

                    const inpBesar = findInputNearLabel(/porsi\s*besar/i, used) ||
                        findInputByAttr(allInputs, used, /porsi[\s_-]*besar|\bbesar\b/);
                    if (inpBesar && setVal(inpBesar, matched.besar)) {
                        used.add(inpBesar);
                        filled++;
                        parts.push('B:' + matched.besar);
                    }

                    const inpKecil = findInputNearLabel(/porsi\s*kecil/i, used) ||
                        findInputByAttr(allInputs, used, /porsi[\s_-]*kecil|\bkecil\b/);
                    if (inpKecil && setVal(inpKecil, matched.kecil)) {
                        used.add(inpKecil);
                        filled++;
                        parts.push('K:' + matched.kecil);
                    }

                    const inpKurir = findInputByAttr(allInputs, used, /nama\s*lengkap|kurir|driver/) ||
                        findInputNearLabel(/nama\s*kurir|kurir|driver|pengantar/i, used);
                    if (inpKurir && driverName && setVal(inpKurir, driverName)) {
                        used.add(inpKurir);
                        filled++;
                        parts.push('Kurir: ' + driverName);
                    }

                    const inpPlat = findInputByAttr(allInputs, used, /plat|nopol|nomor\s*polisi|1234/) ||
                        findInputNearLabel(/plat|nopol|nomor\s*polisi|kendaraan/i, used);
                    if (inpPlat && matched.plat && setVal(inpPlat, matched.plat)) {
                        used.add(inpPlat);
                        filled++;
                        parts.push('Plat: ' + matched.plat);
                    }

                    const inpRitase = findInputByAttr(allInputs, used, /ritase|urutan|contoh:\s*1/) ||
                        findInputNearLabel(/urutan\s*ke|ritase/i, used);
                    if (inpRitase && (!inpRitase.value || inpRitase.value.trim() === '' || inpRitase.value.trim() === '0')) {
                        if (setVal(inpRitase, '1')) {
                            used.add(inpRitase);
                            filled++;
                        }
                    }

                    if (filled > 0) {
                        checkKurirCheckbox();
                    }
                    return { filled, summary: parts.join(' | ') };
                }

                window.__sipgnCheckSelectedKpm = function(retryCount) {
                    if (!isTugasPengirimanPage()) return;

                    const rawName = getSelectedKpmRawName();
                    if (!rawName) {
                        if (lastHandledRawKey !== null) {
                            lastHandledRawKey = null;
                            lastFilledOk = false;
                            if (window.SipgnDataBridge && window.SipgnDataBridge.onSelectionCleared) {
                                window.SipgnDataBridge.onSelectionCleared();
                            }
                        }
                        return;
                    }

                    const rawKey = cleanText(rawName);
                    if (!rawKey) return;
                    if (rawKey === lastHandledRawKey && lastFilledOk) return;

                    const payload = getMasterPayload();
                    if (!payload || !Array.isArray(payload.schools) || payload.schools.length === 0) return;

                    const matched = findMatchingSchool(rawName, payload.schools);
                    if (!matched) {
                        if (rawKey !== lastHandledRawKey) {
                            lastHandledRawKey = rawKey;
                            lastFilledOk = true;
                            if (window.SipgnDataBridge && window.SipgnDataBridge.onSchoolUnmatched) {
                                window.SipgnDataBridge.onSchoolUnmatched(rawName);
                            }
                        }
                        return;
                    }

                    const drivers = payload.drivers || {};
                    const driverName = drivers[matched.armada] || '';
                    const res = fillDistribusi(matched, driverName);

                    if (res.filled > 0) {
                        lastHandledRawKey = rawKey;
                        lastFilledOk = true;
                        if (retryTimer) { clearTimeout(retryTimer); retryTimer = null; }
                        if (window.SipgnDataBridge && window.SipgnDataBridge.onAutoFilled) {
                            window.SipgnDataBridge.onAutoFilled(matched.nama, res.summary);
                        }
                    } else if ((retryCount || 0) < 3) {
                        if (retryTimer) clearTimeout(retryTimer);
                        const nextRetry = (retryCount || 0) + 1;
                        retryTimer = setTimeout(function() {
                            window.__sipgnCheckSelectedKpm(nextRetry);
                        }, nextRetry * 280);
                    }
                };

                // Trigger manual dari tombol "ISI TUGAS PENGIRIMAN" di popup
                window.__sipgnForceFillDistribusi = function() {
                    const payload = getMasterPayload();
                    if (!payload || !Array.isArray(payload.schools) || payload.schools.length === 0) {
                        return 'EMPTY_MASTER';
                    }
                    const rawName = getSelectedKpmRawName();
                    if (!rawName) {
                        return 'NO_SELECTION';
                    }
                    const matched = findMatchingSchool(rawName, payload.schools);
                    if (!matched) {
                        return 'UNMATCHED:' + rawName;
                    }
                    const drivers = payload.drivers || {};
                    const driverName = drivers[matched.armada] || '';
                    const res = fillDistribusi(matched, driverName);
                    if (res.filled > 0) {
                        lastHandledRawKey = cleanText(rawName);
                        lastFilledOk = true;
                        if (window.SipgnDataBridge && window.SipgnDataBridge.onAutoFilled) {
                            window.SipgnDataBridge.onAutoFilled(matched.nama, res.summary);
                        }
                        return 'OK:' + matched.nama + '|' + res.summary;
                    }
                    return 'NO_INPUTS:' + matched.nama;
                };

                function scheduleCheck(delay) {
                    if (debounceTimer) clearTimeout(debounceTimer);
                    debounceTimer = setTimeout(function() {
                        debounceTimer = null;
                        window.__sipgnCheckSelectedKpm(0);
                    }, delay || 160);
                }

                // Trigger otomatis saat user klik pilihan di Lokasi Tujuan (PM)
                document.addEventListener('click', function() {
                    setTimeout(function() { window.__sipgnCheckSelectedKpm(0); }, 140);
                    setTimeout(function() { window.__sipgnCheckSelectedKpm(0); }, 450);
                }, true);

                // Observer otomatis saat kartu "Terpilih dari daftar KPM" muncul / berubah
                try {
                    const obs = new MutationObserver(function() {
                        scheduleCheck(180);
                    });
                    obs.observe(document.documentElement, { childList: true, subtree: true, characterData: true });
                } catch (e) {}

                scheduleCheck(250);
            })();
        """.trimIndent()
        webView.evaluateJavascript(hookJs, null)
    }

    fun triggerManualDistribusiFill(onResult: (String) -> Unit) {
        if (!::webView.isInitialized) {
            onResult("⚠️ Browser belum siap.")
            return
        }
        // Pastikan hook sudah terpasang bila halaman baru dimuat / selesai navigasi SPA
        injectAutoDistribusiHook()
        webView.evaluateJavascript(
            "(window.__sipgnForceFillDistribusi ? window.__sipgnForceFillDistribusi() : 'HOOK_MISSING');"
        ) { raw ->
            val result = raw?.let {
                runCatching { org.json.JSONTokener(it).nextValue()?.toString() }.getOrNull()
            }?.trim().orEmpty()
            val message = when {
                result == "EMPTY_MASTER" -> "⚠️ Data PM masih kosong. Tambahkan di menu Kelola Data PM dulu."
                result == "NO_SELECTION" -> "⚠️ Belum ada Lokasi Tujuan (PM) yang dipilih di halaman."
                result.startsWith("UNMATCHED:") -> "ℹ️ \"${result.removePrefix("UNMATCHED:")}\" belum terdaftar di Data PM."
                result.startsWith("NO_INPUTS:") -> "⚠️ ${result.removePrefix("NO_INPUTS:")} terdeteksi, tapi kolom form tidak ditemukan."
                result.startsWith("OK:") -> {
                    val body = result.removePrefix("OK:")
                    val parts = body.split("|", limit = 2)
                    if (parts.size == 2 && parts[1].isNotBlank()) "✅ ${parts[0]} (${parts[1]})"
                    else "✅ Tugas pengiriman terisi: ${parts[0]}"
                }
                else -> "⚠️ Gagal mengisi tugas pengiriman. Pastikan halaman Tugas Pengiriman terbuka."
            }
            onResult(message)
        }
    }

    data class Fase2Data(
        val totalPorsi: String,
        val namaKurir: String,
        val platNomor: String,
        val tanggal: String
    )

    fun readFase2Data(onResult: (Fase2Data?) -> Unit) {
        if (!::webView.isInitialized) {
            onResult(null)
            return
        }
        val js = """
            (function() {
                const bodyText = (document.body ? document.body.innerText : '') || '';
                const matchPorsi = bodyText.match(/Total Porsi Aktual Diterima\s*(\d+)/i)
                    || bodyText.match(/Total Porsi Dikirim\s*(\d+)/i)
                    || bodyText.match(/(\d+)\s*porsi total/i)
                    || bodyText.match(/total aktual dikirim\s*\((\d+)\)/i);
                const matchPlat = bodyText.match(/Plat Kendaraan\s*([A-Z0-9 ]{3,20})/i);
                const matchKurir = bodyText.match(/Kurir\s*([A-Za-z0-9\s\/.-]{2,50})/i);
                const matchTgl = bodyText.match(/(\d{1,2}\s+[A-Za-z]+\s+\d{4})/)
                    || bodyText.match(/(\d{1,2}\/\d{1,2}\/\d{4})/)
                    || bodyText.match(/(\d{4}-\d{2}-\d{2})/);

                return JSON.stringify({
                    hasAnyMatch: Boolean(matchPorsi || matchPlat),
                    totalPorsi: matchPorsi ? matchPorsi[1] : '0',
                    platNomor: matchPlat ? matchPlat[1].split('\n')[0].trim().toUpperCase() : '',
                    rawKurir: matchKurir ? matchKurir[1].split('\n')[0].trim() : '',
                    tanggal: matchTgl ? matchTgl[1].trim() : ''
                });
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { raw ->
            val jsonStr = raw?.let {
                runCatching { org.json.JSONTokener(it).nextValue()?.toString() }.getOrNull()
            }
            val obj = jsonStr?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (obj == null || !obj.optBoolean("hasAnyMatch", false)) {
                onResult(null)
                return@evaluateJavascript
            }

            val prefs = getSharedPreferences("sipgn_prefs", MODE_PRIVATE)
            val driverCfg = MasterData.getDriverConfig(prefs)
            var platNomor = obj.optString("platNomor", "").trim().uppercase()
            val cleanPlat = platNomor.replace(" ", "")
            var namaKurir = ""

            val matchedArmada = driverCfg.armadas.firstOrNull { armada ->
                val aPlat = armada.plat.replace(" ", "")
                aPlat.isNotEmpty() && cleanPlat.contains(aPlat)
            }
            if (matchedArmada != null) {
                namaKurir = MasterData.getActiveDriver(matchedArmada.id, prefs)
                platNomor = matchedArmada.plat
            } else {
                namaKurir = obj.optString("rawKurir", "").trim()
            }

            val fallbackArmada = driverCfg.armadas.firstOrNull()
            onResult(
                Fase2Data(
                    totalPorsi = obj.optString("totalPorsi", "0").ifBlank { "0" },
                    namaKurir = namaKurir.ifBlank {
                        fallbackArmada?.let { MasterData.getActiveDriver(it.id, prefs) }.orEmpty()
                    },
                    platNomor = platNomor.ifBlank { fallbackArmada?.plat.orEmpty() },
                    tanggal = obj.optString("tanggal", "").trim()
                )
            )
        }
    }

    fun applyFase2ToForm(data: Fase2Data, onResult: (String) -> Unit) {
        if (!::webView.isInitialized) {
            onResult("⚠️ Browser belum siap.")
            return
        }
        val porsiJson = JSONObject.quote(data.totalPorsi)
        val kurirJson = JSONObject.quote(data.namaKurir)
        val platJson = JSONObject.quote(data.platNomor)

        val js = """
            (function() {
                const totalPorsi = $porsiJson;
                const namaKurir = $kurirJson;
                const platNomor = $platJson;

                function isVisibleEditableInput(inp) {
                    if (!inp || inp.disabled || inp.readOnly) return false;
                    const type = (inp.type || 'text').toLowerCase();
                    if (['checkbox', 'radio', 'file', 'hidden', 'search', 'button', 'submit', 'reset'].includes(type)) return false;
                    const style = window.getComputedStyle(inp);
                    if (style.display === 'none' || style.visibility === 'hidden') return false;
                    return inp.getClientRects().length > 0;
                }

                function setVal(inp, val) {
                    if (!inp || val === undefined || val === null || String(val).trim() === '') return false;
                    const proto = inp instanceof HTMLTextAreaElement
                        ? window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement.prototype;
                    const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                    if (setter) setter.call(inp, String(val));
                    else inp.value = String(val);
                    inp.dispatchEvent(new Event('input', { bubbles: true }));
                    inp.dispatchEvent(new Event('change', { bubbles: true }));
                    inp.dispatchEvent(new Event('blur', { bubbles: true }));
                    return true;
                }

                function findInputByAttr(inputs, used, regex) {
                    for (const inp of inputs) {
                        if (used.has(inp)) continue;
                        const haystack = [
                            inp.placeholder || '',
                            inp.name || '',
                            inp.id || '',
                            inp.getAttribute('aria-label') || ''
                        ].join(' ').toLowerCase();
                        if (regex.test(haystack)) return inp;
                    }
                    return null;
                }

                function findInputNearLabel(labelRegex, used) {
                    const els = document.querySelectorAll('label, span, p, div, h1, h2, h3, h4');
                    for (const el of els) {
                        const txt = (el.innerText || el.textContent || '').trim();
                        if (!txt || txt.length > 65 || !labelRegex.test(txt)) continue;
                        if (el.children.length > 3 && el.tagName !== 'LABEL') continue;
                        if (el.tagName === 'LABEL' && el.htmlFor) {
                            const byFor = document.getElementById(el.htmlFor);
                            if (byFor && !used.has(byFor) && isVisibleEditableInput(byFor)) return byFor;
                        }
                        let parent = el.parentElement;
                        for (let i = 0; i < 4 && parent && parent !== document.body; i++) {
                            const candidates = Array.from(parent.querySelectorAll('input, textarea'))
                                .filter(inp => !used.has(inp) && isVisibleEditableInput(inp));
                            if (candidates.length === 1) return candidates[0];
                            if (candidates.length > 1 && i === 0) return candidates[0];
                            parent = parent.parentElement;
                        }
                    }
                    return null;
                }

                const allInputs = Array.from(document.querySelectorAll('input, textarea')).filter(isVisibleEditableInput);
                const used = new Set();
                let filled = 0;

                const inpOmpreng = findInputByAttr(allInputs, used, /ompreng|wadah|jumlah|porsi/)
                    || findInputNearLabel(/ompreng|wadah|jumlah/i, used);
                if (inpOmpreng && setVal(inpOmpreng, totalPorsi)) {
                    used.add(inpOmpreng);
                    filled++;
                }

                const inpKurir = findInputByAttr(allInputs, used, /kurir|nama\s*lengkap|driver/)
                    || findInputNearLabel(/kurir|driver/i, used);
                if (inpKurir && setVal(inpKurir, namaKurir)) {
                    used.add(inpKurir);
                    filled++;
                }

                const inpPlat = findInputByAttr(allInputs, used, /plat|nopol|1234/)
                    || findInputNearLabel(/plat|nopol|kendaraan/i, used);
                if (inpPlat && setVal(inpPlat, platNomor)) {
                    used.add(inpPlat);
                    filled++;
                }

                return filled;
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { raw ->
            val count = raw?.toIntOrNull() ?: 0
            if (count > 0) {
                onResult("✅ Form Pengambilan terisi: ${data.totalPorsi} ompreng | ${data.namaKurir}")
            } else {
                onResult("⚠️ Form Pengambilan tidak ditemukan. Pastikan halaman Pengambilan Ompreng terbuka.")
            }
        }
    }

    private fun injectHeaderLayoutFix() {
        val fixJs = """
            (function() {
                function ensureHeaderFixStyle() {
                    if (document.getElementById('__sipgn_header_fix_style')) return;
                    const style = document.createElement('style');
                    style.id = '__sipgn_header_fix_style';
                    style.textContent = `
                        [data-sipgn-topbar="1"] {
                            position: relative !important;
                            top: auto !important;
                            bottom: auto !important;
                            left: auto !important;
                            right: auto !important;
                            transform: none !important;
                            margin-top: 0 !important;
                            width: 100% !important;
                            max-width: 100% !important;
                            z-index: 20 !important;
                        }
                        [data-sipgn-stepper="1"] {
                            position: relative !important;
                            top: auto !important;
                            bottom: auto !important;
                            left: auto !important;
                            right: auto !important;
                            transform: none !important;
                            height: auto !important;
                            min-height: 44px !important;
                            max-height: none !important;
                            overflow-y: visible !important;
                            overflow-x: auto !important;
                            -webkit-overflow-scrolling: touch !important;
                            box-sizing: border-box !important;
                            z-index: 19 !important;
                        }
                        [data-sipgn-stepper="1"] * {
                            line-height: 1.25 !important;
                        }
                    `;
                    (document.head || document.documentElement).appendChild(style);
                }

                function isInsideModal(el) {
                    let node = el;
                    for (let d = 0; d < 6 && node && node !== document.body; d++) {
                        if (node.getAttribute && (node.getAttribute('role') === 'dialog' || node.getAttribute('aria-modal') === 'true')) {
                            return true;
                        }
                        node = node.parentElement;
                    }
                    return false;
                }

                function findPinnedAncestor(el) {
                    let node = el;
                    let highestPinned = null;
                    for (let d = 0; d < 5 && node && node !== document.body && node !== document.documentElement; d++) {
                        const cs = window.getComputedStyle(node);
                        if (cs.position === 'fixed' || cs.position === 'sticky') {
                            highestPinned = node;
                        }
                        node = node.parentElement;
                    }
                    return highestPinned;
                }

                function findBarContainer(keywordCheck, minH, maxH) {
                    const vw = window.innerWidth || 360;
                    const candidates = document.querySelectorAll('header, nav, div, section');
                    let best = null;
                    let bestArea = Infinity;
                    for (let i = 0; i < candidates.length; i++) {
                        const el = candidates[i];
                        if (isInsideModal(el)) continue;
                        const txt = (el.innerText || '').trim();
                        if (!txt || txt.length > 260) continue;
                        if (!keywordCheck(txt)) continue;
                        const rect = el.getBoundingClientRect();
                        if (rect.width < vw * 0.65) continue;
                        if (rect.height < minH || rect.height > maxH) continue;
                        const area = rect.width * rect.height;
                        if (area < bestArea) {
                            bestArea = area;
                            best = el;
                        }
                    }
                    return best;
                }

                function unpinTopBar(el) {
                    if (!el || el.dataset.sipgnTopbar === '1') return;
                    const cs = window.getComputedStyle(el);
                    const wasFixed = cs.position === 'fixed';
                    const rect = el.getBoundingClientRect();
                    const hHeight = Math.ceil(rect.height || 0);
                    el.setAttribute('data-sipgn-topbar', '1');
                    if (wasFixed && hHeight > 0) {
                        const next = el.nextElementSibling;
                        if (next && next.tagName !== 'SCRIPT' && next.tagName !== 'STYLE') {
                            const ncs = window.getComputedStyle(next);
                            const pt = parseFloat(ncs.paddingTop) || 0;
                            if (pt >= hHeight - 18 && pt <= hHeight + 36) {
                                next.style.setProperty('padding-top', '0px', 'important');
                            }
                        }
                    }
                }

                window.__sipgnFixHeaderOverlap = function() {
                    ensureHeaderFixStyle();

                    // 1. Kunci semua <header> utama (bukan di dalam modal) agar tidak melayang/menimpa konten
                    const headerTags = document.querySelectorAll('header');
                    for (let i = 0; i < headerTags.length; i++) {
                        const h = headerTags[i];
                        if (isInsideModal(h)) continue;
                        const pinned = findPinnedAncestor(h);
                        const target = pinned || h;
                        const cs = window.getComputedStyle(target);
                        if (cs.position === 'fixed' || cs.position === 'sticky') {
                            unpinTopBar(target);
                        }
                    }

                    // 2. Cari bar biru SIPGN · POP bila tidak memakai tag <header>
                    const headerBar = findBarContainer(
                        function(t) { return /SIPGN/i.test(t) && /POP/i.test(t); },
                        36,
                        150
                    );
                    if (headerBar) {
                        const pinned = findPinnedAncestor(headerBar);
                        if (pinned) unpinTopBar(pinned);
                        else {
                            const cs = window.getComputedStyle(headerBar);
                            if (cs.position === 'fixed' || cs.position === 'sticky') {
                                unpinTopBar(headerBar);
                            }
                        }
                    }

                    // 3. Perbaiki bar stepper (1 Menu dan KPM – 4 Bagian Menu)
                    const stepperBar = findBarContainer(
                        function(t) {
                            let hits = 0;
                            if (/Menu dan KPM/i.test(t)) hits++;
                            if (/Porsi dan Sampel/i.test(t)) hits++;
                            if (/Kandungan Gizi/i.test(t)) hits++;
                            if (/Bagian Menu/i.test(t)) hits++;
                            return hits >= 2;
                        },
                        28,
                        160
                    );
                    if (stepperBar) {
                        const pinned = findPinnedAncestor(stepperBar);
                        if (pinned) unpinTopBar(pinned);
                        stepperBar.setAttribute('data-sipgn-stepper', '1');
                    }

                    // 4. Cari sub-header halaman (mis. Tugas Pengiriman / Penugasan Distribusi) yang sticky/fixed
                    const subBars = document.querySelectorAll('nav, div, section');
                    const vw = window.innerWidth || 360;
                    for (let i = 0; i < subBars.length; i++) {
                        const el = subBars[i];
                        if (el.dataset.sipgnTopbar === '1' || isInsideModal(el)) continue;
                        const cs = window.getComputedStyle(el);
                        if (cs.position !== 'sticky' && cs.position !== 'fixed') continue;
                        const rect = el.getBoundingClientRect();
                        if (rect.width < vw * 0.7 || rect.height < 32 || rect.height > 150) continue;
                        if (rect.top > 240) continue;
                        // Hindari bottom bar (menempel di bawah layar)
                        if (rect.bottom > (window.innerHeight || 720) - 8) continue;
                        unpinTopBar(el);
                    }
                };

                window.__sipgnFixHeaderOverlap();
                if (window.__sipgnHeaderFixHooked) return;
                window.__sipgnHeaderFixHooked = true;

                let fixTimer = null;
                function scheduleFix() {
                    if (fixTimer) return;
                    fixTimer = setTimeout(function() {
                        fixTimer = null;
                        window.__sipgnFixHeaderOverlap();
                    }, 180);
                }

                window.addEventListener('resize', scheduleFix, { passive: true });
                try {
                    const obs = new MutationObserver(scheduleFix);
                    obs.observe(document.documentElement, { childList: true, subtree: true });
                } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(fixJs, null)
    }

    // ================================================================
    // MENU OTOMASI INTERNAL DI DALAM BROWSER (TANPA OVERLAY SERVICE)
    // ================================================================
    private fun updateDetectedLabel(schoolName: String?, statusMsg: String) {
        detectedSchoolLabel?.text = if (!schoolName.isNullOrBlank()) {
            "🎯 $schoolName"
        } else {
            "Pilih lokasi tujuan di Tugas Pengiriman → otomatis terisi"
        }
        if (statusMsg.isNotBlank()) {
            showStatus(statusMsg)
        }
    }

    private fun setMenuPanelVisible(visible: Boolean) {
        isPanelVisible = visible
        if (visible) {
            MasterData.ensureLoaded(this)
            refreshDriverCheckboxes()
            updateGiziDateUI()
            updatePanelSize()
        }
        dimBackdrop?.visibility = if (visible) View.VISIBLE else View.GONE
        panelScrollView?.visibility = if (visible) View.VISIBLE else View.GONE
        fabButton?.visibility = if (visible) View.GONE else View.VISIBLE
    }

    private fun updatePanelSize() {
        val container = contentContainer ?: return
        val scroll = panelScrollView ?: return
        val w = if (container.width > 0) container.width else resources.displayMetrics.widthPixels
        val h = if (container.height > 0) container.height else (resources.displayMetrics.heightPixels * 0.85f).toInt()
        val panelW = minOf(dpToPx(360), (w * 0.92f).toInt()).coerceAtLeast(dpToPx(260))
        scroll.maxHeightPx = (h * 0.78f).toInt().coerceAtLeast(dpToPx(240))
        val lp = (scroll.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(panelW, WRAP, Gravity.TOP or Gravity.END)
        lp.width = panelW
        lp.height = WRAP
        scroll.layoutParams = lp
        scroll.requestLayout()
    }

    private fun clampFabPosition() {
        val container = contentContainer ?: return
        val fab = fabButton ?: return
        if (container.width <= 0 || container.height <= 0 || fab.width <= 0 || fab.height <= 0) return
        val pad = dpToPx(6)
        val minTx = -(fab.left - pad).coerceAtLeast(0).toFloat()
        val maxTx = (container.width - fab.right - pad).coerceAtLeast(0).toFloat()
        val minTy = -(fab.top - pad).coerceAtLeast(0).toFloat()
        val maxTy = (container.height - fab.bottom - pad).coerceAtLeast(0).toFloat()
        fab.translationX = fab.translationX.coerceIn(minTx, maxTx)
        fab.translationY = fab.translationY.coerceIn(minTy, maxTy)
    }

    private fun buildFabButton(): TextView {
        val fab = TextView(this).apply {
            text = "⚡"
            contentDescription = "Buka menu otomasi SIPGN"
            setTextColor(Color.WHITE)
            textSize = 23f
            gravity = Gravity.CENTER
            elevation = dpToPx(8).toFloat()
            background = roundedBg(
                Color.parseColor("#0284C7"),
                dpToPx(27).toFloat(),
                Color.parseColor("#38BDF8"),
                dpToPx(2).toFloat()
            )
            layoutParams = FrameLayout.LayoutParams(
                dpToPx(54),
                dpToPx(54),
                Gravity.TOP or Gravity.END
            ).apply {
                marginEnd = dpToPx(12)
                topMargin = dpToPx(72)
            }
            translationX = prefs.getFloat("sipgn_fab_tx", 0f)
            translationY = prefs.getFloat("sipgn_fab_ty", 0f)
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.coerceAtLeast(dpToPx(8))
        var startRawX = 0f
        var startRawY = 0f
        var startTx = 0f
        var startTy = 0f
        var dragged = false

        fab.setOnTouchListener { v, event ->
            val container = contentContainer ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startTx = v.translationX
                    startTy = v.translationY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        val minTx = -(v.left - dpToPx(6)).coerceAtLeast(0).toFloat()
                        val maxTx = (container.width - v.right - dpToPx(6)).coerceAtLeast(0).toFloat()
                        val minTy = -(v.top - dpToPx(6)).coerceAtLeast(0).toFloat()
                        val maxTy = (container.height - v.bottom - dpToPx(6)).coerceAtLeast(0).toFloat()
                        v.translationX = (startTx + dx).coerceIn(minTx, maxTx)
                        v.translationY = (startTy + dy).coerceIn(minTy, maxTy)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        v.performClick()
                        setMenuPanelVisible(true)
                    } else {
                        prefs.edit()
                            .putFloat("sipgn_fab_tx", v.translationX)
                            .putFloat("sipgn_fab_ty", v.translationY)
                            .apply()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        return fab
    }

    private fun buildInternalMenuPanel(): MaxHeightScrollView {
        val scroll = MaxHeightScrollView(this).apply {
            val initW = minOf(dpToPx(360), (resources.displayMetrics.widthPixels * 0.92f).toInt())
            maxHeightPx = (resources.displayMetrics.heightPixels * 0.68f).toInt()
            elevation = dpToPx(12).toFloat()
            isVerticalScrollBarEnabled = true
            translationX = prefs.getFloat("sipgn_panel_tx", 0f)
            translationY = prefs.getFloat("sipgn_panel_ty", 0f)
            layoutParams = FrameLayout.LayoutParams(
                initW,
                WRAP,
                Gravity.TOP or Gravity.END
            ).apply {
                marginEnd = dpToPx(10)
                topMargin = dpToPx(10)
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(14))
            background = roundedBg(
                Color.parseColor("#0F172A"),
                dpToPx(14).toFloat(),
                Color.parseColor("#334155"),
                dpToPx(1).toFloat()
            )
        }

        // ---- Header (bisa ditahan & digeser untuk memindahkan popup) ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dpToPx(8) }
        }
        val titleDragHandle = TextView(this).apply {
            text = "⠿ ⚡ SIPGN POP V.2.0"
            contentDescription = "Geser untuk memindahkan popup"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12.5f
            minHeight = dpToPx(40)
            gravity = Gravity.CENTER_VERTICAL
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dpToPx(8) }
        }
        var dragStartX = 0f
        var dragStartY = 0f
        var panelStartTx = 0f
        var panelStartTy = 0f
        titleDragHandle.setOnTouchListener { _, event ->
            val container = contentContainer ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    panelStartTx = scroll.translationX
                    panelStartTy = scroll.translationY
                    scroll.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragStartX
                    val dy = event.rawY - dragStartY
                    val pad = dpToPx(6)
                    val minTx = -(scroll.left - pad).coerceAtLeast(0).toFloat()
                    val maxTx = (container.width - scroll.right - pad).coerceAtLeast(0).toFloat()
                    val minTy = -(scroll.top - pad).coerceAtLeast(0).toFloat()
                    val maxTy = (container.height - scroll.bottom - pad).coerceAtLeast(0).toFloat()
                    scroll.translationX = (panelStartTx + dx).coerceIn(minTx, maxTx)
                    scroll.translationY = (panelStartTy + dy).coerceIn(minTy, maxTy)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scroll.parent?.requestDisallowInterceptTouchEvent(false)
                    prefs.edit()
                        .putFloat("sipgn_panel_tx", scroll.translationX)
                        .putFloat("sipgn_panel_ty", scroll.translationY)
                        .apply()
                    true
                }
                else -> false
            }
        }
        header.addView(titleDragHandle)
        header.addView(TextView(this).apply {
            text = "✕"
            contentDescription = "Tutup menu"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 15f
            gravity = Gravity.CENTER
            minWidth = dpToPx(44)
            minHeight = dpToPx(40)
            background = roundedBg(Color.parseColor("#334155"), dpToPx(8).toFloat())
            setOnClickListener { setMenuPanelVisible(false) }
        })
        root.addView(header)

        // ---- Sekolah Terdeteksi ----
        detectedSchoolLabel = TextView(this).apply {
            text = "Pilih lokasi tujuan di Tugas Pengiriman → otomatis terisi"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10.5f
            setPadding(0, dpToPx(2), 0, dpToPx(10))
        }
        root.addView(detectedSchoolLabel)

        // ---- Section: Presensi Kurir ----
        root.addView(buildPresensiSection())

        // ---- Divider ----
        root.addView(menuDivider())

        // ---- Tombol Manual Jaga-Jaga: Isi Tugas Pengiriman ----
        root.addView(buildMenuButton("📦 ISI TUGAS PENGIRIMAN", "#2563EB") {
            showStatus("⏳ Mengisi tugas pengiriman...")
            triggerManualDistribusiFill { msg ->
                showStatus(msg)
            }
        })

        // ---- 2 tombol sejajar: Pengambilan & Gizi ----
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        }
        row.addView(buildMenuButton("📦 ISI PENGAMBILAN", "#0D9488") {
            showStatus("⏳ Membaca data Fase 1...")
            readFase2Data { data ->
                if (data != null) {
                    showFase2Preview(data)
                } else {
                    showStatus("⚠️ Data Fase 1 tidak terbaca. Buka halaman detail/distribusi dulu.")
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dpToPx(4) }
        })
        giziButton = buildMenuButton("🍱 GIZI H+1", "#D97706") {
            fetchGizi()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        row.addView(giziButton)
        root.addView(row)

        // ---- Pengaturan Tanggal Gizi ----
        root.addView(buildGiziDateBar())

        // ---- Rekap Master ----
        root.addView(buildMenuButton("📋 ISI DATA PM PENUGASAN", "#9333EA") {
            showRekapInPanel()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        })

        // ---- Pintasan: Salin Laporan WA ----
        root.addView(buildMenuButton("📲 Salin Laporan WA", "#15803D") {
            val report = MasterData.buildWhatsAppSummary(this@BrowserActivity)
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Laporan SIPGN", report))
            showStatus("✅ Laporan harian disalin! Siap ditempel ke WhatsApp.")
            Toast.makeText(this@BrowserActivity, "✅ Laporan harian disalin untuk WA!", Toast.LENGTH_SHORT).show()
        }.apply {
            textSize = 10.5f
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        })

        // ---- Status ----
        statusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 9.5f
            setPadding(0, dpToPx(8), 0, dpToPx(4))
        }
        root.addView(statusText)

        // ---- Preview container ----
        previewContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        root.addView(previewContainer)

        scroll.addView(root)
        return scroll
    }

    private fun openMainMenuSection(extraKey: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(extraKey, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun buildPresensiSection(): LinearLayout {
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                Color.parseColor("#1E293B"),
                dpToPx(8).toFloat(),
                Color.parseColor("#334155"),
                dpToPx(1).toFloat()
            )
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dpToPx(10) }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dpToPx(6) }
        }
        headerRow.addView(TextView(this).apply {
            text = "🛵 PRESENSI KURIR AKTIF"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dpToPx(8) }
        })
        headerRow.addView(TextView(this).apply {
            text = "⚙️ Atur Armada"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 10.5f
            gravity = Gravity.CENTER
            minHeight = dpToPx(36)
            setPadding(dpToPx(10), dpToPx(6), dpToPx(10), dpToPx(6))
            background = roundedBg(
                Color.parseColor("#0F172A"),
                dpToPx(6).toFloat(),
                Color.parseColor("#38BDF8"),
                dpToPx(1).toFloat()
            )
            setTypeface(null, android.graphics.Typeface.BOLD)
            setOnClickListener { openMainMenuSection("open_drivers") }
        })
        section.addView(headerRow)

        presensiEmptyLabel = TextView(this).apply {
            text = "Belum ada nama driver. Ketuk 'Atur Armada' untuk mengisi."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10.5f
            setPadding(0, dpToPx(2), 0, dpToPx(2))
        }
        section.addView(presensiEmptyLabel)

        val grid = GridLayout(this).apply {
            columnCount = 2
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        presensiGrid = grid

        refreshDriverCheckboxes()
        section.addView(grid)
        return section
    }

    private fun refreshDriverCheckboxes() {
        val grid = presensiGrid ?: return
        val cfg = MasterData.getDriverConfig(prefs)
        grid.removeAllViews()
        driverCheckboxes.clear()

        var visibleCount = 0
        val showArmadaTag = cfg.armadas.size > 2
        cfg.armadas.forEachIndexed { idx, armada ->
            val shortTag = armada.label.trim().let {
                if (it.startsWith("Armada ", ignoreCase = true)) "A${it.substring(7).trim()}"
                else it.take(6).ifBlank { "A${idx + 1}" }
            }
            listOf(1 to armada.driver1, 2 to armada.driver2).forEach { (slot, rawName) ->
                val displayName = formatDriverDisplay(rawName)
                if (displayName.isBlank()) return@forEach
                val key = MasterData.presensiKey(armada.id, slot)
                val cb = CheckBox(this).apply {
                    text = if (showArmadaTag) "$displayName ($shortTag)" else displayName
                    setTextColor(Color.parseColor("#F8FAFC"))
                    textSize = 11f
                    minHeight = dpToPx(42)
                    setPadding(dpToPx(4), dpToPx(6), dpToPx(4), dpToPx(6))
                    isChecked = prefs.getBoolean(key, true)
                    setOnCheckedChangeListener { _, checked ->
                        prefs.edit().putBoolean(key, checked).apply()
                    }
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    }
                }
                driverCheckboxes.add(key to cb)
                grid.addView(cb)
                visibleCount++
            }
        }
        presensiEmptyLabel?.visibility = if (visibleCount == 0) View.VISIBLE else View.GONE
    }

    private fun formatDriverDisplay(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.lowercase().split(Regex("\\s+")).joinToString(" ") { part ->
            part.replaceFirstChar { ch -> ch.titlecase() }
        }
    }

    private fun buildGiziDateBar(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                Color.parseColor("#1E293B"),
                dpToPx(8).toFloat(),
                Color.parseColor("#B45309"),
                dpToPx(1).toFloat()
            )
            setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(8) }
        }

        giziDateLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#FCD34D"))
            textSize = 10.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dpToPx(6) }
        }
        card.addView(giziDateLabel)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }

        btnRow.addView(buildMenuButton("◀ -1", "#334155") {
            shiftGiziDate(-1)
        }.apply {
            textSize = 10.5f
            minHeight = dpToPx(40)
            setPadding(dpToPx(4), dpToPx(8), dpToPx(4), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 0.85f).apply { marginEnd = dpToPx(6) }
        })

        btnRow.addView(buildMenuButton("📅 Tgl", "#B45309") {
            openGiziDatePicker()
        }.apply {
            textSize = 10.5f
            minHeight = dpToPx(40)
            setPadding(dpToPx(4), dpToPx(8), dpToPx(4), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1.3f).apply { marginEnd = dpToPx(6) }
        })

        btnRow.addView(buildMenuButton("+1 ▶", "#334155") {
            shiftGiziDate(1)
        }.apply {
            textSize = 10.5f
            minHeight = dpToPx(40)
            setPadding(dpToPx(4), dpToPx(8), dpToPx(4), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 0.85f).apply { marginEnd = dpToPx(6) }
        })

        btnRow.addView(buildMenuButton("H+1", "#475569") {
            prefs.edit().remove(KEY_GIZI_MANUAL_DATE).apply()
            updateGiziDateUI()
            showStatus("🔄 Tanggal gizi direset ke H+1 otomatis.")
        }.apply {
            textSize = 10.5f
            minHeight = dpToPx(40)
            setPadding(dpToPx(4), dpToPx(8), dpToPx(4), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 0.8f)
        })

        card.addView(btnRow)
        updateGiziDateUI()
        return card
    }

    private fun getActiveGiziDate(): Pair<Date, Boolean> {
        val manualStr = prefs.getString(KEY_GIZI_MANUAL_DATE, null)
        if (!manualStr.isNullOrBlank()) {
            val parsed = runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(manualStr)
            }.getOrNull()
            if (parsed != null) return parsed to true
        }
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 1) }
        return cal.time to false
    }

    private fun setManualGiziDate(year: Int, monthZeroBased: Int, dayOfMonth: Int) {
        val cal = Calendar.getInstance().apply {
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        prefs.edit().putString(KEY_GIZI_MANUAL_DATE, iso).apply()
        updateGiziDateUI()
    }

    private fun shiftGiziDate(days: Int) {
        val (current, _) = getActiveGiziDate()
        val cal = Calendar.getInstance().apply {
            time = current
            add(Calendar.DAY_OF_MONTH, days)
        }
        setManualGiziDate(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
        val disp = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(cal.time)
        showStatus("📅 Target tanggal gizi: $disp")
    }

    private fun updateGiziDateUI() {
        val (date, isManual) = getActiveGiziDate()
        val fmtShort = SimpleDateFormat("dd/MM", Locale.US).format(date)
        val fmtFull = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(date)
        val modeTag = if (isManual) "Manual" else "H+1 Otomatis"
        giziDateLabel?.text = "📅 Tanggal Gizi: $fmtFull ($modeTag)"
        giziButton?.text = if (isManual) "🍱 GIZI ($fmtShort)" else "🍱 GIZI H+1"
    }

    private fun openGiziDatePicker() {
        val (current, _) = getActiveGiziDate()
        val cal = Calendar.getInstance().apply { time = current }
        val themedCtx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        DatePickerDialog(
            themedCtx,
            { _, y, m, d ->
                setManualGiziDate(y, m, d)
                fetchGizi()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun fetchGizi() {
        val (targetDate, isManual) = getActiveGiziDate()
        val sheetUrl = MasterData.getGiziSheetUrl(prefs)
        val localPath = MasterData.getGiziLocalFilePath(prefs)
        val localName = MasterData.getGiziLocalFileName(prefs)
        val sourceMode = MasterData.getGiziSourceMode(prefs)
        val fmtDisp = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(targetDate)
        val srcLabel = if (sourceMode == MasterData.GIZI_SOURCE_LOCAL && localName.isNotBlank()) {
            "file Excel ($localName)"
        } else {
            "Google Sheets"
        }
        showStatus(
            if (isManual) "⏳ Membaca data gizi ($fmtDisp) dari $srcLabel..."
            else "⏳ Membaca data gizi H+1 ($fmtDisp) dari $srcLabel..."
        )
        lifecycleScope.launch {
            val result = GiziRepository.fetchGiziForDateFromConfig(
                targetDate = targetDate,
                sheetUrl = sheetUrl,
                localFilePath = localPath,
                localFileName = localName,
                sourceMode = sourceMode
            )
            result.onSuccess { gizi ->
                showStatus("✅ Data gizi (${gizi.dateLabel}) ditemukan!")
                showGiziPreview(gizi.dateLabel, gizi.porsiBesar, gizi.porsiKecil)
            }
            result.onFailure { e ->
                showStatus("❌ ${e.message}")
                if (e is MissingSheetUrlException) {
                    previewContainer?.removeAllViews()
                    val card = LinearLayout(this@BrowserActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBg(
                            Color.parseColor("#1E293B"),
                            dpToPx(6).toFloat(),
                            Color.parseColor("#F59E0B"),
                            dpToPx(1).toFloat()
                        )
                        setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
                        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
                    }
                    card.addView(menuLabel("⚠️ Sumber data Gizi belum diatur (Google Sheets / Excel .xls/.xlsx).", "#FACC15", bold = true))
                    card.addView(buildMenuButton("📊 ATUR DATA GIZI", "#7C3AED") {
                        openMainMenuSection("open_gizi_sheet")
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(8) }
                    })
                    previewContainer?.addView(card)
                }
            }
        }
    }

    private fun showGiziPreview(dateLabel: String, porsiBesar: List<Double>, porsiKecil: List<Double>) {
        previewContainer?.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                Color.parseColor("#1E293B"),
                dpToPx(6).toFloat(),
                Color.parseColor("#38BDF8"),
                dpToPx(1).toFloat()
            )
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        }

        card.addView(menuLabel("🍱 DATA GIZI ($dateLabel):", "#38BDF8", bold = true))

        card.addView(menuLabel("🔵 PORSI BESAR:", "#4ADE80", bold = true))
        if (porsiBesar.size >= 5) {
            card.addView(menuLabel("Energi: ${porsiBesar[0]} | Protein: ${porsiBesar[1]}g | Lemak: ${porsiBesar[2]}g", "#F8FAFC"))
            card.addView(menuLabel("KH: ${porsiBesar[3]}g | Serat: ${porsiBesar[4]}g", "#F8FAFC"))
        }

        card.addView(menuLabel("🟡 PORSI KECIL:", "#FACC15", bold = true, topMargin = dpToPx(6)))
        if (porsiKecil.size >= 5) {
            card.addView(menuLabel("Energi: ${porsiKecil[0]} | Protein: ${porsiKecil[1]}g | Lemak: ${porsiKecil[2]}g", "#F8FAFC"))
            card.addView(menuLabel("KH: ${porsiKecil[3]}g | Serat: ${porsiKecil[4]}g", "#F8FAFC"))
        }

        card.addView(buildMenuButton("✅ MASUKKAN KE FORM", "#16A34A") {
            applyGiziToForm(porsiBesar, porsiKecil)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(8) }
        })

        previewContainer?.addView(card)
    }

    private fun applyGiziToForm(porsiBesar: List<Double>, porsiKecil: List<Double>) {
        if (!::webView.isInitialized) return
        val besarJson = JSONArray(porsiBesar).toString()
        val kecilJson = JSONArray(porsiKecil).toString()
        showStatus("⏳ Mengisi data gizi ke form...")
        webView.evaluateJavascript(
            """
            (function() {
                const besar = $besarJson;
                const kecil = $kecilJson;
                function setNativeValue(elem, val) {
                    if (!elem) return;
                    elem.focus();
                    const proto = elem instanceof HTMLTextAreaElement ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                    const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
                    if (setter) setter.call(elem, val); else elem.value = val;
                    elem.dispatchEvent(new Event('input', { bubbles: true }));
                    elem.dispatchEvent(new Event('change', { bubbles: true }));
                    elem.dispatchEvent(new Event('blur', { bubbles: true }));
                }
                const inputs = Array.from(document.querySelectorAll('input[type="number"], input[type="text"]'))
                    .filter(el => el.offsetParent !== null && !el.disabled && !el.readOnly);
                let filled = 0;
                if (inputs.length >= 10) {
                    for (let i = 0; i < 5; i++) {
                        if (besar[i] !== undefined) { setNativeValue(inputs[i], String(besar[i])); filled++; }
                    }
                    for (let i = 0; i < 5; i++) {
                        if (kecil[i] !== undefined) { setNativeValue(inputs[5 + i], String(kecil[i])); filled++; }
                    }
                } else if (inputs.length >= 5) {
                    for (let i = 0; i < 5; i++) {
                        if (besar[i] !== undefined) { setNativeValue(inputs[i], String(besar[i])); filled++; }
                    }
                }
                return filled;
            })();
            """.trimIndent()
        ) { res ->
            val count = res?.toIntOrNull() ?: 0
            if (count > 0) {
                showStatus("✅ $count kolom gizi berhasil diisi ke form!")
                Toast.makeText(this, "✅ $count kolom gizi terisi!", Toast.LENGTH_SHORT).show()
                setMenuPanelVisible(false)
            } else {
                showStatus("⚠️ Kolom input gizi tidak ditemukan di halaman saat ini.")
            }
        }
    }

    private fun showFase2Preview(data: Fase2Data) {
        previewContainer?.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                Color.parseColor("#1E293B"),
                dpToPx(6).toFloat(),
                Color.parseColor("#10B981"),
                dpToPx(1).toFloat()
            )
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        }

        card.addView(menuLabel("📦 DATA PENGAMBILAN (OMPRENG):", "#10B981", bold = true))
        card.addView(menuLabel("Jumlah Ompreng: ${data.totalPorsi}", "#FACC15"))
        card.addView(menuLabel("Kurir: ${data.namaKurir}", "#F8FAFC"))
        card.addView(menuLabel("Plat: ${data.platNomor}", "#F8FAFC"))
        if (data.tanggal.isNotEmpty()) card.addView(menuLabel("Tanggal: ${data.tanggal}", "#F8FAFC"))

        card.addView(buildMenuButton("✅ ISI KE FORM PENGAMBILAN", "#10B981") {
            showStatus("⏳ Mengisi form Pengambilan...")
            applyFase2ToForm(data) { msg ->
                showStatus(msg)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                if (msg.startsWith("✅")) setMenuPanelVisible(false)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(8) }
        })

        previewContainer?.addView(card)
        showStatus("✅ Data Fase 1 terbaca: ${data.totalPorsi} ompreng | ${data.namaKurir}")
    }

    private fun showRekapInPanel() {
        MasterData.ensureLoaded(this)
        previewContainer?.removeAllViews()
        val unique = MasterData.getUniqueSchools()
        val driverCfg = MasterData.getDriverConfig(prefs)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                Color.parseColor("#1E293B"),
                dpToPx(6).toFloat(),
                Color.parseColor("#334155"),
                dpToPx(1).toFloat()
            )
            setPadding(dpToPx(8), dpToPx(8), dpToPx(8), dpToPx(8))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpToPx(6) }
        }

        val statuses = MasterData.getAllDailyStatuses(this)
        val sppgTitle = driverCfg.sppgName.ifBlank { "PM" }
        card.addView(menuLabel("📊 REKAP & TRACKER HARIAN $sppgTitle (${unique.size} PM)", "#38BDF8", bold = true))
        card.addView(menuLabel("Ketuk nama PM untuk ubah status: ⬜ Belum → 🚚 Dikirim → ✅ Selesai", "#94A3B8"))

        if (unique.isEmpty()) {
            card.addView(
                menuLabel(
                    "Belum ada data PM tersimpan.\nTambahkan Sekolah / Posyandu SPPG Anda lewat tombol di bawah.",
                    "#94A3B8",
                    topMargin = dpToPx(8)
                )
            )
        } else {
            val colors = listOf("#38BDF8", "#FACC15", "#4ADE80", "#C084FC", "#FB923C")
            val emojis = listOf("🔵", "🟡", "🟢", "🟣", "🟠")
            val knownIds = driverCfg.armadas.map { it.id.uppercase() }.toSet()

            fun addTrackerRow(s: com.sipgn.pop.data.SchoolData) {
                val tag = if (s.kategori.equals("Posyandu", true)) "[Posyandu] " else ""
                var cur = statuses[s.id] ?: 0
                fun render(tv: TextView) {
                    val icon = when (cur) {
                        2 -> "✅"
                        1 -> "🚚"
                        else -> "⬜"
                    }
                    tv.text = "$icon $tag${s.nama}: K=${s.kecil} B=${s.besar}"
                    tv.setTextColor(
                        Color.parseColor(
                            when (cur) {
                                2 -> "#4ADE80"
                                1 -> "#FACC15"
                                else -> "#F8FAFC"
                            }
                        )
                    )
                }
                val tv = menuLabel("", "#F8FAFC").apply {
                    setPadding(dpToPx(4), dpToPx(6), dpToPx(4), dpToPx(6))
                    minHeight = dpToPx(32)
                    setOnClickListener {
                        cur = (cur + 1) % 3
                        MasterData.setDailyStatus(this@BrowserActivity, s.id, cur)
                        render(this)
                    }
                }
                render(tv)
                card.addView(tv)
            }

            driverCfg.armadas.forEachIndexed { idx, armada ->
                val list = unique.filter { it.armada.equals(armada.id, ignoreCase = true) }
                val sumK = list.sumOf { it.kecil }
                val sumB = list.sumOf { it.besar }
                val platLabel = armada.plat.ifBlank { "Plat belum diatur" }
                val colorHex = colors[idx % colors.size]
                val emoji = emojis[idx % emojis.size]
                card.addView(menuLabel("$emoji ${armada.label.uppercase()} | $platLabel", colorHex, bold = true, topMargin = if (idx == 0) dpToPx(8) else dpToPx(10)))
                card.addView(menuLabel("Total: K=$sumK | B=$sumB | Jumlah=${sumK + sumB}", "#4ADE80"))
                if (list.isEmpty()) {
                    card.addView(menuLabel("• (Belum ada PM di armada ini)", "#94A3B8"))
                } else {
                    list.forEach { s -> addTrackerRow(s) }
                }
            }

            val others = unique.filter { !knownIds.contains(it.armada.uppercase()) }
            if (others.isNotEmpty()) {
                val sumOK = others.sumOf { it.kecil }
                val sumOB = others.sumOf { it.besar }
                card.addView(menuLabel("⚪ ARMADA LAIN", "#94A3B8", bold = true, topMargin = dpToPx(10)))
                card.addView(menuLabel("Total: K=$sumOK | B=$sumOB | Jumlah=${sumOK + sumOB}", "#4ADE80"))
                others.forEach { s -> addTrackerRow(s) }
            }

            card.addView(buildMenuButton("🚀 KLIK UNTUK KONFIRMASI", "#16A34A") {
                if (!::webView.isInitialized) return@buildMenuButton
                showStatus("⏳ Menjalankan rekap otomatis...")
                webView.evaluateJavascript(
                    """
                    (function() {
                        const schools = ${getSchoolsJson()};
                        let matchCount = 0;
                        const allCards = Array.from(document.querySelectorAll('div, tr, li, section')).filter(el => {
                            return el.innerText && el.innerText.length < 500 && el.querySelectorAll('input:not([type="checkbox"]):not([type="radio"]):not([type="file"]):not([type="hidden"])').length >= 1;
                        });
                        schools.forEach(data => {
                            const cleanTargetName = data.nama.toUpperCase().replace(/[^A-Z0-9]/g, '');
                            let targetCard = allCards.find(card => {
                                const text = card.innerText.toUpperCase().replace(/[^A-Z0-9]/g, '');
                                return text.includes(cleanTargetName);
                            });
                            if (targetCard) {
                                let cardContainer = targetCard;
                                let numberInputs = cardContainer.querySelectorAll('input:not([type="checkbox"]):not([type="radio"]):not([type="file"]):not([type="hidden"])');
                                if (numberInputs.length < 1) {
                                    for (let p = 0; p < 4; p++) {
                                        if (!cardContainer.parentElement || cardContainer.parentElement.tagName === 'BODY') break;
                                        cardContainer = cardContainer.parentElement;
                                        numberInputs = cardContainer.querySelectorAll('input:not([type="checkbox"]):not([type="radio"]):not([type="file"]):not([type="hidden"])');
                                        if (numberInputs.length >= 1) break;
                                    }
                                }
                                numberInputs.forEach((input, index) => {
                                    let fieldContainer = input.parentElement;
                                    let filled = false;
                                    for (let k = 0; k < 4; k++) {
                                        if (fieldContainer && fieldContainer.innerText) {
                                            const textLabel = fieldContainer.innerText.toUpperCase();
                                            if (textLabel.includes('PORSI KECIL')) {
                                                setNativeValue(input, data.kecil);
                                                filled = true;
                                                break;
                                            } else if (textLabel.includes('PORSI BESAR')) {
                                                setNativeValue(input, data.besar);
                                                filled = true;
                                                break;
                                            }
                                        }
                                        if (fieldContainer.parentElement) fieldContainer = fieldContainer.parentElement;
                                    }
                                    if (!filled) {
                                        if (numberInputs.length === 2) {
                                            if (index === 0) setNativeValue(input, data.besar);
                                            else if (index === 1) setNativeValue(input, data.kecil);
                                        } else if (numberInputs.length === 1) {
                                            setNativeValue(input, data.besar);
                                        }
                                    }
                                });
                                if (numberInputs.length > 0) matchCount++;
                            }
                        });
                        function setNativeValue(elem, val) {
                            const proto = elem instanceof HTMLTextAreaElement ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                            const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
                            if (setter) setter.call(elem, val); else elem.value = val;
                            elem.dispatchEvent(new Event('input', { bubbles: true }));
                            elem.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                        return matchCount;
                    })();
                    """.trimIndent()
                ) { raw ->
                    val count = raw?.toIntOrNull() ?: 0
                    val msg = "✅ Selesai! Berhasil mengisi $count KPM."
                    showStatus(msg)
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = dpToPx(12)
            })
        }

        card.addView(buildMenuButton("⚙️ TAMBAH / UBAH DATA PM & SEKOLAH", "#0284C7") {
            openMainMenuSection("open_master_data")
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dpToPx(8)
        })

        previewContainer?.addView(card)
    }

    private fun showStatus(msg: String) {
        statusText?.text = msg
    }

    private fun buildMenuButton(text: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 11f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dpToPx(42)
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            background = roundedBg(Color.parseColor(colorHex), dpToPx(8).toFloat())
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setOnClickListener { onClick() }
        }
    }

    private fun menuLabel(
        text: String,
        colorHex: String,
        bold: Boolean = false,
        topMargin: Int = 0
    ): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(colorHex))
            textSize = 10f
            if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                if (topMargin > 0) this.topMargin = topMargin
            }
        }
    }

    private fun menuDivider(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(MATCH, 1).apply {
            topMargin = dpToPx(6)
            bottomMargin = dpToPx(6)
        }
        setBackgroundColor(Color.parseColor("#334155"))
    }

    private fun roundedBg(fillColor: Int, radius: Float, strokeColor: Int? = null, strokeWidth: Float = 0f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = radius
            if (strokeColor != null && strokeWidth > 0f) {
                setStroke(strokeWidth.toInt(), strokeColor)
            }
        }
    }

    private fun getSchoolsJson(): String {
        val arr = JSONArray()
        MasterData.getExpandedSchools().forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("nama", s.nama)
                    put("kecil", s.kecil)
                    put("besar", s.besar)
                    put("armada", s.armada)
                    put("plat", MasterData.resolvePlat(s, prefs))
                }
            )
        }
        return arr.toString()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("sipgn_prefs", MODE_PRIVATE)
        MasterData.ensureLoaded(this)

        val requiredPermissions = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPermissions.isNotEmpty()) {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        // Top Bar (Kiri: Home ke menu aplikasi, Kanan: Beranda SIPGN)
        val topBar = FrameLayout(this).apply {
            setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8))
            setBackgroundColor(Color.parseColor("#1E293B"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val homeBtn = TextView(this).apply {
            text = "🏠 Home"
            contentDescription = "Kembali ke menu aplikasi"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dpToPx(96)
            minHeight = dpToPx(44)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dpToPx(14), dpToPx(8), dpToPx(14), dpToPx(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(8).toFloat()
                setColor(Color.parseColor("#0D9488"))
                setStroke(dpToPx(1), Color.parseColor("#2DD4BF"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
            setOnClickListener {
                val intent = Intent(this@BrowserActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
                finish()
            }
        }
        topBar.addView(homeBtn)

        val sipgnHomeBtn = TextView(this).apply {
            text = "🌐 Beranda SIPGN"
            contentDescription = "Kembali ke beranda SIPGN"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dpToPx(112)
            minHeight = dpToPx(44)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(8).toFloat()
                setColor(Color.parseColor("#0284c7"))
                setStroke(dpToPx(1), Color.parseColor("#38BDF8"))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
            setOnClickListener {
                if (::webView.isInitialized) {
                    webView.loadUrl("https://pop-sipgn.bgn.go.id")
                    setMenuPanelVisible(false)
                    Toast.makeText(this@BrowserActivity, "Membuka beranda SIPGN...", Toast.LENGTH_SHORT).show()
                }
            }
        }
        topBar.addView(sipgnHomeBtn)

        rootLayout.addView(topBar)

        // Container WebView + menu internal ⚡ (tanpa overlay di luar aplikasi)
        val container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }
        contentContainer = container

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.setGeolocationEnabled(true)

            addJavascriptInterface(PhotoBridge(), "SipgnPhotoBridge")
            addJavascriptInterface(DistribusiBridge(), "SipgnDataBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectPhotoHooks()
                    injectAutoDistribusiHook()
                    injectHeaderLayoutFix()
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    runOnUiThread {
                        request?.grant(request.resources)
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, false)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    // Batalkan request sebelumnya jika masih menggantung
                    cancelPendingPhotoRequest()
                    this@BrowserActivity.filePathCallback = filePathCallback
                    pendingPhotoMode = PendingPhotoMode.FILE_CHOOSER

                    val allowMultiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    showPhotoSourceDialog(
                        allowMultiple = allowMultiple,
                        mode = PendingPhotoMode.FILE_CHOOSER,
                        requestId = null
                    )
                    return true
                }
            }
        }
        container.addView(webView)

        val backdrop = View(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            visibility = View.GONE
            elevation = dpToPx(6).toFloat()
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            setOnClickListener { setMenuPanelVisible(false) }
        }
        dimBackdrop = backdrop
        container.addView(backdrop)

        val menuPanel = buildInternalMenuPanel().apply {
            visibility = View.GONE
        }
        panelScrollView = menuPanel
        container.addView(menuPanel)

        val fab = buildFabButton()
        fabButton = fab
        container.addView(fab)

        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isPanelVisible) updatePanelSize()
            clampFabPosition()
        }

        rootLayout.addView(container)
        setContentView(rootLayout)

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.setPadding(
                dpToPx(12) + sysBars.left,
                dpToPx(8) + sysBars.top,
                dpToPx(12) + sysBars.right,
                dpToPx(8)
            )
            val bottomSpace = maxOf(sysBars.bottom, imeInsets.bottom)
            rootLayout.setPadding(0, 0, 0, bottomSpace)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isPanelVisible -> setMenuPanelVisible(false)
                    ::webView.isInitialized && webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        webView.loadUrl("https://pop-sipgn.bgn.go.id")
    }

    override fun onResume() {
        super.onResume()
        MasterData.ensureLoaded(this)
        refreshDriverCheckboxes()
        updateGiziDateUI()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        contentContainer?.post {
            if (isPanelVisible) updatePanelSize()
            clampFabPosition()
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.__sipgnFixHeaderOverlap && window.__sipgnFixHeaderOverlap();", null)
            }
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        activePhotoDialog?.dismiss()
        activePhotoDialog = null
        cancelPendingPhotoRequest()
        if (::webView.isInitialized) {
            runCatching { webView.removeJavascriptInterface("SipgnPhotoBridge") }
            runCatching { webView.removeJavascriptInterface("SipgnDataBridge") }
        }
        super.onDestroy()
    }
}
