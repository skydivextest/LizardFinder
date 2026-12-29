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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    var threshold by remember { mutableFloatStateOf(0.25f) }
    var statusText by remember { mutableStateOf("Hazır") }
    var isIndexing by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var indexingJob by remember { mutableStateOf<Job?>(null) }
    var matches by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var isUpdating by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        availableUpdate = UpdateChecker.checkForUpdate()
    }

    if (availableUpdate != null) {
        val update = availableUpdate!!
        AlertDialog(
            onDismissRequest = { if (!isUpdating) availableUpdate = null },
            title = { Text("Yeni sürüm mevcut: " + update.tagName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Güncelleme indirilecek. İmza anahtarı aynıysa indeksiniz korunur.")
                    if (isUpdating) {
                        LinearProgressIndicator(progress = { updateProgress }, modifier = Modifier.fillMaxWidth())
                        Text("İndiriliyor: %" + (updateProgress * 100).toInt())
                    }
                }
            },
            confirmButton = {
                Button(enabled = !isUpdating, onClick = {
                    scope.launch {
                        isUpdating = true
                        val ok = UpdateChecker.downloadAndInstall(context, update) { p -> updateProgress = p }
                        isUpdating = false
                        if (!ok) Toast.makeText(context, "Güncelleme indirilemedi", Toast.LENGTH_SHORT).show()
                        else availableUpdate = null
                    }
                }) { Text("İndir ve Güncelle") }
            },
            dismissButton = {
                TextButton(enabled = !isUpdating, onClick = { availableUpdate = null }) { Text("Daha Sonra") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Yerel AI Galeri Bulucu", style = MaterialTheme.typography.headlineSmall)
            TextButton(enabled = !isUpdating, onClick = {
                scope.launch {
                    statusText = "Güncelleme kontrol ediliyor..."
                    val found = UpdateChecker.checkForUpdate()
                    if (found != null) availableUpdate = found
                    else statusText = "En güncel sürümü kullanıyorsunuz"
                }
            }) { Text("Güncelle") }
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
                valueRange = 0.05f..0.90f
            )
            Text(
                "Düşük eşik daha fazla kertenkeleyi yakalar; yanlış olanların tikini kaldırabilirsiniz.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!isIndexing) {
                Button(
                    enabled = !isSearching,
                    onClick = {
                        indexingJob = scope.launch {
                            isIndexing = true
                            progress = 0f
                            statusText = "Yapay zeka modeli yükleniyor..."
                            val ready = clipEngine.initialize()
                            if (!ready) {
                                statusText = "Model dosyaları eksik."
                                isIndexing = false
                                return@launch
                            }
                            val allPhotos = galleryRepo.loadAllPhotos()
                            val existingIds = db.photoEmbeddingDao().getAllIds().toSet()
                            val toIndex = allPhotos.filter { it.mediaId !in existingIds }
                            if (toIndex.isEmpty()) {
                                statusText = "Tüm fotoğraflar zaten indekslenmiş. Toplam: " + db.photoEmbeddingDao().count()
                                isIndexing = false
                                return@launch
                            }
                            statusText = toIndex.size.toString() + " yeni fotoğraf taranıyor..."

                            val batch = mutableListOf<PhotoEmbeddingEntity>()
                            for ((idx, photo) in toIndex.withIndex()) {
                                if (!isActive) break
                                val vec = clipEngine.encodeImage(photo.contentUri) ?: continue
                                batch.add(
                                    PhotoEmbeddingEntity.fromFloatArray(
                                        photo.mediaId,
                                        photo.contentUri.toString(),
                                        photo.displayName,
                                        photo.dateModified,
                                        vec
                                    )
                                )
                                val done = idx + 1
                                progress = done.toFloat() / toIndex.size.toFloat()
                                statusText = "İndekslendi: " + done + " / " + toIndex.size
                                if (batch.size >= 10) {
                                    db.photoEmbeddingDao().upsertAll(batch)
                                    batch.clear()
                                }
                            }
                            if (batch.isNotEmpty()) {
                                db.photoEmbeddingDao().upsertAll(batch)
                            }
                            val totalCount = db.photoEmbeddingDao().count()
                            statusText = if (isActive) {
                                "Tamamlandı. Toplam kayıtlı: " + totalCount
                            } else {
                                "Durduruldu. Şu ana kadar kayıtlı: " + totalCount
                            }
                            isIndexing = false
                        }
                    }
                ) {
                    Text("Galeriyi İndeksle")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        indexingJob?.cancel()
                        statusText = "Durduruluyor..."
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
                        statusText = "Arama hazırlanıyor..."
                        val ready = clipEngine.initialize()
                        if (!ready) {
                            statusText = "Model dosyaları eksik."
                            isSearching = false
                            return@launch
                        }
                        val tok = tokenizer ?: withContext(Dispatchers.IO) {
                            ClipBpeTokenizer(context)
                        }.also { tokenizer = it }

                        val posPrompts = HighRecallMatcher.expandPositivePrompts(query)
                        val negPrompts = HighRecallMatcher.defaultNegativePrompts
                        val posVecs = posPrompts.mapNotNull { clipEngine.encodeText(tok.tokenize(it)) }
                        val negVecs = negPrompts.mapNotNull { clipEngine.encodeText(tok.tokenize(it)) }

                        val allIndexed = db.photoEmbeddingDao().getAll()
                        if (allIndexed.isEmpty()) {
                            statusText = "Henüz indekslenmiş fotoğraf yok. Önce 'Galeriyi İndeksle'ye basın."
                            isSearching = false
                            return@launch
                        }
                        val found = HighRecallMatcher.findAllMatches(allIndexed, posVecs, negVecs, threshold)
                        matches = found
                        selectedIds = found.map { it.photo.mediaId }.toSet()
                        statusText = found.size.toString() + " eşleşme bulundu (" + allIndexed.size + " fotoğraf içinde)."
                        isSearching = false
                    }
                }
            ) {
                Text("Hepsini Bul")
            }
        }

        if (isIndexing) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth()
            )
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
                            isSearching = false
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
