package com.example.stampcam

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.provider.MediaStore
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface { StampScreen() } } }
    }
}

@Composable
fun StampScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var photoPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val preview by produceState<Bitmap?>(initialValue = null, photoPath) {
        value = photoPath?.let { p -> withContext(Dispatchers.IO) { loadBitmap(File(p), 1200) } }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) {
            photoPath = pendingPath
            status = null
        }
    }

    fun takePhoto() {
        val dir = File(ctx.cacheDir, "photos").apply { mkdirs() }
        val file = File.createTempFile("photo_", ".jpg", dir)
        pendingPath = file.absolutePath
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        launcher.launch(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("StampCam", style = MaterialTheme.typography.headlineMedium)

        Button(onClick = { takePhoto() }, modifier = Modifier.fillMaxWidth()) {
            Text(if (photoPath == null) "Foto aufnehmen" else "Neues Foto aufnehmen")
        }

        preview?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "Vorschau",
                modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                contentScale = ContentScale.Fit
            )
        }

        if (photoPath != null) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Text für das Foto") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val path = photoPath ?: return@Button
                    saving = true
                    scope.launch {
                        status = try {
                            withContext(Dispatchers.IO) { stampAndSave(ctx, File(path), text) }
                            "Gespeichert in der Galerie (Pictures/StampCam)"
                        } catch (e: Exception) {
                            "Fehler: ${e.message}"
                        }
                        saving = false
                    }
                }
            ) { Text(if (saving) "Speichere…" else "In Galerie speichern") }
        }

        status?.let { Text(it) }
    }
}

/** Lädt das Foto (verkleinert) und korrigiert die Drehung anhand der EXIF-Daten. */
fun loadBitmap(file: File, maxSide: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("Foto konnte nicht gelesen werden")

    val degrees = when (ExifInterface(file.path)
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (degrees == 0f) return bmp
    val m = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
}

/** Zeichnet Text + Datum/Uhrzeit unten rechts auf das Bild. */
fun stamp(src: Bitmap, text: String, date: Date): Bitmap {
    val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(bmp)
    val size = bmp.width.coerceAtMost(bmp.height) * 0.04f
    val margin = size
    val stamp = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(date)
    val content = if (text.isBlank()) stamp else "${text.trim()}\n$stamp"
    val layoutWidth = (bmp.width * 0.7f).toInt()

    fun layout(paint: TextPaint) = StaticLayout.Builder
        .obtain(content, 0, content.length, paint, layoutWidth)
        .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
        .build()

    val outline = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = size * 0.18f
    }
    val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; color = Color.WHITE; style = Paint.Style.FILL
    }
    val outlineLayout = layout(outline)
    val fillLayout = layout(fill)

    canvas.save()
    canvas.translate(bmp.width - margin - layoutWidth, bmp.height - margin - fillLayout.height)
    outlineLayout.draw(canvas)
    fillLayout.draw(canvas)
    canvas.restore()
    return bmp
}

/** Erstellt das Bild mit Stempel und speichert es in der Galerie (Pictures/StampCam). */
fun stampAndSave(ctx: android.content.Context, file: File, text: String) {
    val original = loadBitmap(file, 4096)
    val result = stamp(original, text, Date(file.lastModified()))

    val name = "StampCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/StampCam")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: error("Konnte Datei nicht anlegen")
    resolver.openOutputStream(uri)?.use { result.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ?: error("Konnte Datei nicht schreiben")
    values.clear()
    values.put(MediaStore.Images.Media.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
}
