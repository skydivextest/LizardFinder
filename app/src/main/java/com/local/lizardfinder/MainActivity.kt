package com.local.lizardfinder

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.local.lizardfinder.ai.ClipBpeTokenizer
import com.local.lizardfinder.ai.ClipEngine
import com.local.lizardfinder.ai.HighRecallMatcher
import com.local.lizardfinder.ai.SearchMatch
import com.local.lizardfinder.data.AppDatabase
import com.local.lizardfinder.data.PhotoEmbeddingEntity
import com.local.lizardfinder.media.GalleryRepository
import com.local.lizardfinder.update.AppUpdate
import com.local.lizardfinder.update.UpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LizardFinderScreen()
                }
            }
        }
    }
}

@Composable
fun LizardFinderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val galleryRepo = remember { GalleryRepository(context) }
    val db = remember { AppDatabase.getInstance(context) }
    val clipEngine = remember { ClipEngine(context) }
    var tokenizer by remember { mutableStateOf<ClipBpeTokenizer?>(null) }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    Manifest.permission.READ_MEDIA_IMAGES
                else
                    Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    var query by remember { mutableStateOf("lizard") }
    var albumName by remember { mutableStateOf("Lizards") }
    var threshold by remember { mutableFloatStateOf(0.50f) }
    var onlyCamera by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Sürüm: v" + BuildConfig.VERSION_NAME + " — Hazır") }
    var isIndexing by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var indexedCount by remember { mutableIntStateOf(0) }
    var totalGalleryCount by remember { mutableIntStateOf(0) }
    var indexingJob by remember { mutableStateOf<Job?>(null) }
    var matches by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var isUpdating by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        availableUpdate = UpdateChecker.checkForUpdate()
    }

    LaunchedEffect(hasPermission, onlyCamera) {
        if (hasPermission && !isIndexing) {
            val existing = db.photoEmbeddingDao().count()
            val total = galleryRepo.loadAllPhotos(onlyCamera = onlyCamera).size
            indexedCount = existing
            totalGalleryCount = total
        }
    }

    if (availableUpdate != null) {
        val upd = availableUpdate!!
        AlertDialog(
            onDismissRequest = { if (!isUpdating) availableUpdate = null },
            title = { Text("Yeni sürüm mevcut: " + upd.tagName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("İndeksiniz silinmeden doğrudan güncellenecektir.")
                    if (isUpdating) {
                        LinearProgressIndicator(
                            progress = { updateProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("İndiriliyor: %" + (updateProgress * 100).toInt())
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isUpdating,
                    onClick = {
                        scope.launch {
                            isUpdating = true
                            val ok = UpdateChecker.downloadAndInstall(context, upd) { p ->
                                updateProgress = p
                            }
                            isUpdating = false
                            if (!ok) {
                                Toast.makeText(context, "Güncelleme indirilemedi", Toast.LENGTH_SHORT).show()
                            } else {
                                availableUpdate = null
                            }
                        }
                    }
                ) {
                    Text("İndir ve Güncelle")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isUpdating,
                    onClick = { availableUpdate = null }
                ) {
                    Text("Daha Sonra")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Yerel AI Galeri Bulucu", style = MaterialTheme.typography.titleLarge)
            TextButton(
                enabled = !isUpdating,
                onClick = {
                    scope.launch {
                        statusText = "Güncelleme kontrol ediliyor..."
                        val found = UpdateChecker.checkForUpdate()
                        if (found != null) {
                            availableUpdate = found
                        } else {
                            statusText = "En güncel sürümü kullanıyorsunuz (v" + BuildConfig.VERSION_NAME + ")"
                        }
                    }
                }
            ) {
                Text("Güncelle")
            }
        }

        if (!hasPermission) {
            Button(onClick = {
                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    Manifest.permission.READ_MEDIA_IMAGES
                else
                    Manifest.permission.READ_EXTERNAL_STORAGE
                permLauncher.launch(perm)
            }) {
                Text("Galeri İznini Ver")
            }
            return@Column
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Aranacak nesne (örn. lizard)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Column {
            val pct = (threshold * 100).toInt()
            Text("Yakalama hassasiyeti (Eşik: %" + pct + ")")
            Slider(
                value = threshold,
                onValueChange = { threshold = it },
                valueRange = 0.05f..0.95f
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !onlyCamera,
                onClick = { if (!isIndexing) onlyCamera = false },
                label = { Text("Tüm Galeri") }
            )
            FilterChip(
                selected = onlyCamera,
                onClick = { if (!isIndexing) onlyCamera = true },
                label = { Text("Sadece Kamera") }
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!isIndexing) {
                Button(
                    enabled = !isSearching,
                    onClick = {
                        indexingJob = scope.launch {
                            isIndexing = true
                            val batch = mutableListOf<PhotoEmbeddingEntity>()
                            var wasCancelled = false
                            var skipped = 0
                            try {
                                statusText = "Aşama 1: Model yükleniyor..."
                                val ready = clipEngine.initialize()
                                if (!ready) {
                                    statusText = "Model yüklenemedi (dosyaları kontrol edin)."
                                    return@launch
                                }

                                statusText = "Aşama 2: Galeri listesi okunuyor..."
                                val allPhotos = galleryRepo.loadAllPhotos(onlyCamera = onlyCamera)
                                totalGalleryCount = allPhotos.size
                                val existingIds = db.photoEmbeddingDao().getAllIds().toSet()
                                indexedCount = existingIds.size

                                val toIndex = allPhotos.filter { it.mediaId !in existingIds }
                                if (toIndex.isEmpty()) {
                                    statusText = "Seçili klasördeki tüm fotoğraflar zaten indekslenmiş."
                                    return@launch
                                }

                                for ((idx, photo) in toIndex.withIndex()) {
                                    if (!isActive) {
                                        wasCancelled = true
                                        break
                                    }
                                    try {
                                        if (idx == 0) {
                                            statusText = "Aşama 3: Görsel okunuyor (" + photo.displayName + ")..."
                                        }
                                        val buf = clipEngine.prepareImageBuffer(photo.contentUri)
                                        if (buf == null) {
                                            skipped += 1
                                            if (idx == 0) {
                                                statusText = "İlk görsel okunamadı, atlandı (" + photo.displayName + ")"
                                            }
                                            continue
                                        }
                                        if (idx == 0) {
                                            statusText = "Aşama 4: AI çalışıyor (" + photo.displayName + ")..."
                                        }
                                        val vec = clipEngine.encodePreparedBuffer(buf)
                                        if (vec == null) {
                                            skipped += 1
                                            statusText = "Atlandı (" + skipped + "): " + (clipEngine.lastError ?: "bilinmeyen")
                                            continue
                                        }
                                        batch.add(
                                            PhotoEmbeddingEntity.fromFloatArray(
                                                photo.mediaId,
                                                photo.contentUri.toString(),
                                                photo.displayName,
                                                photo.dateModified,
                                                vec
                                            )
                                        )
                                        indexedCount += 1
                                        statusText = "Taranıyor: " + indexedCount + " / " + totalGalleryCount +
                                            (if (skipped > 0) " (atlanan: " + skipped + ")" else "")
                                        if (batch.size >= 15) {
                                            db.photoEmbeddingDao().upsertAll(batch.toList())
                                            batch.clear()
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (e: Exception) {
                                        skipped += 1
                                        statusText = "Bir görsel atlandı: " + (e.message ?: "hata")
                                    }
                                }
                            } catch (_: CancellationException) {
                                wasCancelled = true
                            } catch (e: Exception) {
                                statusText = "Genel hata: " + (e.message ?: "bilinmeyen")
                            } finally {
                                withContext(NonCancellable) {
                                    try {
                                        if (batch.isNotEmpty()) {
                                            db.photoEmbeddingDao().upsertAll(batch.toList())
                                            batch.clear()
                                        }
                                        val saved = db.photoEmbeddingDao().count()
                                        indexedCount = saved
                                        val errHint = if (skipped > 0 && clipEngine.lastError != null) " | " + clipEngine.lastError else ""
                                        statusText = if (wasCancelled) {
                                            "Durduruldu. Kayıtlı: " + saved + " (atlanan: " + skipped + ")" + errHint
                                        } else {
                                            "Tamamlandı. Kayıtlı: " + saved + " (atlanan: " + skipped + ")" + errHint
                                        }
                                    } catch (e: Exception) {
                                        statusText = "İndeks kaydedilemedi: " + (e.message ?: e.javaClass.simpleName)
                                    } finally {
                                        isIndexing = false
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Text("Galeriyi İndeksle")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        indexingJob?.cancel()
                    }
                ) {
                    Text("Durdur")
                }
            }

            Button(
                enabled = !isSearching && !isIndexing,
                onClick = {
                    scope.launch {
                        isSearching = true
                        try {
                            val cleanQuery = query.trim()
                            if (cleanQuery.isEmpty()) {
                                statusText = "Önce aranacak bir ifade yazın."
                                return@launch
                            }
                            statusText = "Arama hazırlanıyor..."
                            if (!clipEngine.initialize()) {
                                statusText = "Model yüklenemedi: " + (clipEngine.lastError ?: "dosyaları kontrol edin")
                                return@launch
                            }
                            val tok = tokenizer ?: withContext(Dispatchers.IO) {
                                ClipBpeTokenizer(context)
                            }.also { tokenizer = it }

                            val posPrompts = HighRecallMatcher.expandPositivePrompts(cleanQuery)
                            val negPrompts = HighRecallMatcher.defaultNegativePrompts
                            val posVecs = posPrompts.mapNotNull { clipEngine.encodeText(tok.tokenize(it)) }
                            val negVecs = negPrompts.mapNotNull { clipEngine.encodeText(tok.tokenize(it)) }
                            if (posVecs.isEmpty()) {
                                statusText = "Arama metni AI modeline dönüştürülemedi."
                                return@launch
                            }

                            val allIndexed = db.photoEmbeddingDao().getAll()
                            indexedCount = allIndexed.size
                            if (allIndexed.isEmpty()) {
                                statusText = "Henüz indekslenmiş fotoğraf yok."
                                matches = emptyList()
                                selectedIds = emptySet()
                                return@launch
                            }
                            val found = HighRecallMatcher.findAllMatches(allIndexed, posVecs, negVecs, threshold)
                            matches = found
                            selectedIds = found.map { it.photo.mediaId }.toSet()
                            statusText = found.size.toString() + " eşleşme bulundu (" + allIndexed.size + " fotoğraf içinde)."
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            statusText = "Arama hatası: " + (e.message ?: e.javaClass.simpleName)
                        } finally {
                            isSearching = false
                        }
                    }
                }
            ) {
                Text("Hepsini Bul")
            }
        }

        if (totalGalleryCount > 0) {
            val denom = totalGalleryCount.coerceAtLeast(1)
            val overallProgress = (indexedCount.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
            val progressPct = (overallProgress * 100).toInt()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LinearProgressIndicator(
                    progress = { overallProgress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "İndeks: " + indexedCount + " / " + totalGalleryCount + " (%" + progressPct + ")",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Text(statusText, style = MaterialTheme.typography.bodyMedium)

        if (matches.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = albumName,
                    onValueChange = { albumName = it },
                    label = { Text("Albüm adı") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(
                    enabled = !isSearching && !isIndexing && selectedIds.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            isSearching = true
                        try {
                            val uris = matches
                                .filter { it.photo.mediaId in selectedIds }
                                .map { Uri.parse(it.photo.contentUri) }
                            val count = galleryRepo.copyToAlbum(uris, albumName)
                            Toast.makeText(
                                context,
                                count.toString() + " fotoğraf Pictures/" + albumName + " albümüne eklendi",
                                Toast.LENGTH_LONG
                            ).show()
                            statusText = count.toString() + " fotoğraf albüme kopyalandı."
                        } catch (e: Exception) {
                            statusText = "Albüme kopyalama hatası: " + (e.message ?: e.javaClass.simpleName)
                        } finally {
                            isSearching = false
                        }
                        }
                    }
                ) {
                    Text("Albüme Ekle (" + selectedIds.size + ")")
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(100.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(matches, key = { it.photo.mediaId }) { match ->
                val isSelected = match.photo.mediaId in selectedIds
                val matchPct = (match.probability * 100).toInt()
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .border(
                            width = if (isSelected) 3.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable {
                            selectedIds = if (isSelected) {
                                selectedIds - match.photo.mediaId
                            } else {
                                selectedIds + match.photo.mediaId
                            }
                        }
                ) {
                    AsyncImage(
                        model = match.photo.contentUri,
                        contentDescription = match.photo.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        text = "%" + matchPct,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}