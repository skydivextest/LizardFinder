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
    var threshold by remember { mutableFloatStateOf(0.25f) }
    var statusText by remember { mutableStateOf("Hazır") }
    var isBusy by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Yerel AI Galeri Bulucu", style = MaterialTheme.typography.headlineSmall)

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
            Text("Yakalama hassasiyeti (Eşik: \${(threshold * 100).toInt()}%)")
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
            Button(
                enabled = !isBusy,
                onClick = {
                    scope.launch {
                        isBusy = true
                        statusText = "Yapay zeka modeli yükleniyor..."
                        val ready = clipEngine.initialize()
                        if (!ready) {
                            statusText = "Model dosyaları eksik."
                            isBusy = false
                            return@launch
                        }
                        val allPhotos = galleryRepo.loadAllPhotos()
                        val existingIds = db.photoEmbeddingDao().getAllIds().toSet()
                        val toIndex = allPhotos.filter { it.mediaId !in existingIds }
                        statusText = "\${toIndex.size} yeni fotoğraf taranıyor..."

                        val batch = mutableListOf<PhotoEmbeddingEntity>()
                        for ((idx, photo) in toIndex.withIndex()) {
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
                            if (batch.size >= 20) {
                                db.photoEmbeddingDao().upsertAll(batch)
                                batch.clear()
                                statusText = "İndekslendi: \${idx + 1}/\${toIndex.size}"
                            }
                        }
                        if (batch.isNotEmpty()) db.photoEmbeddingDao().upsertAll(batch)
                        statusText = "Tamamlandı. Toplam kayıtlı fotoğraf: \${db.photoEmbeddingDao().count()}"
                        isBusy = false
                    }
                }
            ) {
                Text("Galeriyi İndeksle")
            }

            Button(
                enabled = !isBusy,
                onClick = {
                    scope.launch {
                        isBusy = true
                        statusText = "Arama hazırlanıyor..."
                        val ready = clipEngine.initialize()
                        if (!ready) {
                            statusText = "Model dosyaları eksik."
                            isBusy = false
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
                        val found = HighRecallMatcher.findAllMatches(allIndexed, posVecs, negVecs, threshold)
                        matches = found
                        selectedIds = found.map { it.photo.mediaId }.toSet()
                        statusText = "\${found.size} eşleşme bulundu."
                        isBusy = false
                    }
                }
            ) {
                Text("Hepsini Bul")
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
                    enabled = !isBusy && selectedIds.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            isBusy = true
                            val uris = matches
                                .filter { it.photo.mediaId in selectedIds }
                                .map { Uri.parse(it.photo.contentUri) }
                            val count = galleryRepo.copyToAlbum(uris, albumName)
                            Toast.makeText(
                                context,
                                "\${count} fotoğraf Pictures/\${albumName} albümüne eklendi",
                                Toast.LENGTH_LONG
                            ).show()
                            statusText = "\${count} fotoğraf albüme kopyalandı."
                            isBusy = false
                        }
                    }
                ) {
                    Text("Albüme Ekle (\${selectedIds.size})")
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
                        text = "\${(match.probability * 100).toInt()}%",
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
