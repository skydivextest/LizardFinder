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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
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
import com.local.lizardfinder.ai.FeedbackStore
import com.local.lizardfinder.ai.HighRecallMatcher
import com.local.lizardfinder.ai.SearchMatch
import com.local.lizardfinder.data.AppDatabase
import com.local.lizardfinder.media.GalleryCategory
import com.local.lizardfinder.media.GalleryPhoto
import com.local.lizardfinder.media.GalleryRepository
import com.local.lizardfinder.service.IndexingService
import com.local.lizardfinder.service.IndexingState
import com.local.lizardfinder.update.AppUpdate
import com.local.lizardfinder.update.UpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    var selectedCategory by remember { mutableStateOf(GalleryCategory.ALL) }
    var manualFolderUri by remember { mutableStateOf<Uri?>(null) }
    var manualFolderPhotos by remember { mutableStateOf<List<GalleryPhoto>?>(null) }
    var manualFolderName by remember { mutableStateOf<String?>(null) }
    var isLoadingFolder by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Sürüm: v" + BuildConfig.VERSION_NAME + " — Hazır") }
    var isIndexing by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var indexedCount by remember { mutableIntStateOf(0) }
    var totalGalleryCount by remember { mutableIntStateOf(0) }
    val serviceState by IndexingState.progress.collectAsState()
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    var rejectedIds by remember(query) {
        mutableStateOf(FeedbackStore.getRejectedIds(context, query))
    }
    var pendingReject by remember { mutableStateOf<SearchMatch?>(null) }

    LaunchedEffect(serviceState) {
        if (serviceState.hasUpdate) {
            isIndexing = serviceState.isRunning
            indexedCount = serviceState.indexedCount
            if (serviceState.totalCount > 0) {
                totalGalleryCount = serviceState.totalCount
            }
            if (serviceState.statusText.isNotBlank()) {
                statusText = serviceState.statusText
            }
        }
    }
    var matches by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var isUpdating by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) { }
            isLoadingFolder = true
            manualFolderPhotos = null
            manualFolderUri = uri
            manualFolderName = uri.lastPathSegment?.substringAfterLast(':') ?: "Seçilen klasör"
            matches = emptyList()
            selectedIds = emptySet()
        }
    }

    LaunchedEffect(Unit) {
        availableUpdate = UpdateChecker.checkForUpdate()
    }

    LaunchedEffect(hasPermission, selectedCategory, manualFolderUri) {
        if (hasPermission && !isIndexing) {
            val photos = if (manualFolderUri != null) {
                try {
                    galleryRepo.loadTreePhotos(manualFolderUri!!).also { manualFolderPhotos = it }
                } catch (e: Exception) {
                    statusText = "Klasör okunamadı: " + (e.message ?: e.javaClass.simpleName)
                    emptyList()
                } finally {
                    isLoadingFolder = false
                }
            } else {
                isLoadingFolder = false
                manualFolderPhotos = null
                galleryRepo.loadAllPhotos(category = selectedCategory)
            }
            val indexedIds = db.photoEmbeddingDao().getAllIds().toSet()
            indexedCount = photos.count { it.mediaId in indexedIds }
            totalGalleryCount = photos.size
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
                ) { Text("İndir ve Güncelle") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isUpdating,
                    onClick = { availableUpdate = null }
                ) { Text("Daha Sonra") }
            }
        )
    }

    if (pendingReject != null) {
        val target = pendingReject!!
        AlertDialog(
            onDismissRequest = { pendingReject = null },
            title = { Text("Emin misiniz?") },
            text = { Text("Bu görsel 'Bu değil' olarak işaretlenecek ve buna çok benzeyen görseller de sonuçlardan elenecek.") },
            confirmButton = {
                Button(
                    onClick = {
                        val updatedIds = FeedbackStore.addRejectedId(
                            context, query, target.photo.mediaId
                        )
                        rejectedIds = updatedIds
                        val rejectedVec = target.photo.toFloatArray()
                        val remaining = matches.filter { candidate ->
                            if (candidate.photo.mediaId in updatedIds) return@filter false
                            val sim = ClipEngine.cosineSimilarity(
                                candidate.photo.toFloatArray(), rejectedVec
                            )
                            sim < 0.80f
                        }
                        val autoRemoved = matches.size - remaining.size
                        matches = remaining
                        selectedIds = selectedIds.intersect(remaining.map { it.photo.mediaId }.toSet())
                        statusText = if (autoRemoved > 1) {
                            "Bu değil olarak işaretlendi (" + (autoRemoved - 1) + " benzer görsel daha elendi)."
                        } else {
                            "Bu değil olarak işaretlendi."
                        }
                        pendingReject = null
                    }
                ) { Text("Evet") }
            },
            dismissButton = {
                TextButton(onClick = { pendingReject = null }) { Text("İptal") }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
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
                        if (found != null) availableUpdate = found
                        else statusText = "En güncel sürümü kullanıyorsunuz (v" + BuildConfig.VERSION_NAME + ")"
                    }
                }
            ) { Text("Güncelle") }
        }

        if (!hasPermission) {
            Button(onClick = {
                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    Manifest.permission.READ_MEDIA_IMAGES
                else Manifest.permission.READ_EXTERNAL_STORAGE
                permLauncher.launch(perm)
            }) { Text("Galeri İznini Ver") }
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
            Slider(value = threshold, onValueChange = { threshold = it }, valueRange = 0.05f..0.95f)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                enabled = !isIndexing && !isSearching && !isLoadingFolder,
                onClick = { folderPicker.launch(null) }
            ) { Text("Klasör Seç") }
            if (manualFolderUri != null) {
                TextButton(
                    enabled = !isIndexing && !isSearching,
                    onClick = {
                        manualFolderUri = null
                        manualFolderPhotos = null
                        manualFolderName = null
                    }
                ) { Text("Galeriye Dön") }
            }
            if (rejectedIds.isNotEmpty()) {
                TextButton(
                    enabled = !isIndexing && !isSearching,
                    onClick = {
                        FeedbackStore.clearRejected(context, query)
                        rejectedIds = emptySet()
                        statusText = "Öğrenilen 'Bu değil' kayıtları sıfırlandı."
                    }
                ) { Text("Sıfırla (" + rejectedIds.size + ")") }
            }
        }
        if (manualFolderUri != null) {
            Text(
                if (isLoadingFolder) "Klasör taranıyor..." else "Manuel klasör: " + (manualFolderName ?: "Seçilen klasör"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Text("Galeri kategorisi", style = MaterialTheme.typography.labelLarge)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(GalleryCategory.values().toList()) { category ->
                FilterChip(
                    selected = selectedCategory == category,
                    enabled = !isIndexing && !isSearching,
                    onClick = {
                        selectedCategory = category
                        manualFolderUri = null
                        manualFolderPhotos = null
                        manualFolderName = null
                        matches = emptyList()
                        selectedIds = emptySet()
                    },
                    label = { Text(category.title) }
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!isIndexing) {
                Button(
                    enabled = !isSearching && !isLoadingFolder,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        isIndexing = true
                        statusText = "Arka plan servisi başlatılıyor..."
                        IndexingService.start(context, selectedCategory, manualFolderUri)
                    }
                ) { Text("Galeriyi İndeksle") }
            } else {
                OutlinedButton(onClick = {
                    IndexingService.stop(context)
                    statusText = "Durduruluyor..."
                }) { Text("Durdur") }
            }

            Button(
                enabled = !isSearching && !isIndexing && !isLoadingFolder,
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

                            val categoryPhotos = manualFolderPhotos ?: galleryRepo.loadAllPhotos(category = selectedCategory)
                            val categoryIds = categoryPhotos.map { it.mediaId }.toSet()
                            val allIndexed = db.photoEmbeddingDao().getAll()
                            val currentRejectedIds = FeedbackStore.getRejectedIds(context, cleanQuery)
                            rejectedIds = currentRejectedIds
                            val rejectedVecs = allIndexed
                                .filter { it.mediaId in currentRejectedIds }
                                .map { it.toFloatArray() }

                            val filteredIndexed = allIndexed.filter { it.mediaId in categoryIds }
                            indexedCount = filteredIndexed.size
                            if (filteredIndexed.isEmpty()) {
                                statusText = "Bu kategoride indekslenmiş fotoğraf yok. Önce kategoriyi indeksleyin."
                                matches = emptyList()
                                selectedIds = emptySet()
                                return@launch
                            }
                            val (found, diag) = HighRecallMatcher.findAllMatchesWithDiagnostics(
                                photos = filteredIndexed,
                                positiveEmbeddings = posVecs,
                                negativeEmbeddings = negVecs,
                                threshold = threshold,
                                rejectedIds = currentRejectedIds,
                                rejectedVectors = rejectedVecs
                            )
                            matches = found
                            selectedIds = found.map { it.photo.mediaId }.toSet()
                            statusText = found.size.toString() + " eşleşme bulundu (" +
                                filteredIndexed.size + " fotoğraf içinde: " + selectedCategory.title + ")." +
                                if (found.isEmpty()) "\nTeşhis: " + diag.toShortText() else ""
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            statusText = "Arama hatası: " + (e.message ?: e.javaClass.simpleName)
                        } finally {
                            isSearching = false
                        }
                    }
                }
            ) { Text("Hepsini Bul") }
        }

        if (totalGalleryCount > 0) {
            val overallProgress = (indexedCount.toFloat() / totalGalleryCount.coerceAtLeast(1)).coerceIn(0f, 1f)
            val progressPct = (overallProgress * 100).toInt()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LinearProgressIndicator(progress = { overallProgress }, modifier = Modifier.fillMaxWidth())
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
                                val uris = matches.filter { it.photo.mediaId in selectedIds }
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
                ) { Text("Albüme Ekle (" + selectedIds.size + ")") }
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
                    modifier = Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                        .border(
                            width = if (isSelected) 3.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable {
                            selectedIds = if (isSelected) selectedIds - match.photo.mediaId
                            else selectedIds + match.photo.mediaId
                        }
                ) {
                    AsyncImage(
                        model = match.photo.contentUri,
                        contentDescription = match.photo.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0xCCB71C1C))
                            .clickable { pendingReject = match },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "✕",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Text(
                        text = "%" + matchPct,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomEnd)
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
