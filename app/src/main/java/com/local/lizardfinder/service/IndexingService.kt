package com.local.lizardfinder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.local.lizardfinder.MainActivity
import com.local.lizardfinder.R
import com.local.lizardfinder.ai.ClipEngine
import com.local.lizardfinder.data.AppDatabase
import com.local.lizardfinder.data.PhotoEmbeddingEntity
import com.local.lizardfinder.media.GalleryCategory
import com.local.lizardfinder.media.GalleryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class IndexingProgress(
    val isRunning: Boolean = false,
    val indexedCount: Int = 0,
    val totalCount: Int = 0,
    val skippedCount: Int = 0,
    val statusText: String = "",
    val hasUpdate: Boolean = false
)

object IndexingState {
    private val _progress = MutableStateFlow(IndexingProgress())
    val progress: StateFlow<IndexingProgress> = _progress.asStateFlow()

    fun update(block: (IndexingProgress) -> IndexingProgress) {
        _progress.value = block(_progress.value)
    }
}

class IndexingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var indexingJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                indexingJob?.cancel()
                updateNotification("Durduruluyor...", 0, 0, indeterminate = true)
                return START_NOT_STICKY
            }

            ACTION_START -> {
                if (indexingJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                val categoryName = intent.getStringExtra(EXTRA_CATEGORY) ?: GalleryCategory.ALL.name
                val category = runCatching { GalleryCategory.valueOf(categoryName) }
                    .getOrDefault(GalleryCategory.ALL)
                val folderUriStr = intent.getStringExtra(EXTRA_FOLDER_URI)
                val folderUri = folderUriStr?.let { Uri.parse(it) }

                startForegroundCompat(buildNotification("Hazırlanıyor...", 0, 0, indeterminate = true))
                acquireWakeLock()
                startIndexing(category, folderUri)
            }
        }
        return START_NOT_STICKY
    }

    private fun startIndexing(category: GalleryCategory, folderUri: Uri?) {
        indexingJob = serviceScope.launch {
            val galleryRepo = GalleryRepository(applicationContext)
            val db = AppDatabase.getInstance(applicationContext)
            val clipEngine = ClipEngine(applicationContext)

            val batch = mutableListOf<PhotoEmbeddingEntity>()
            var wasCancelled = false
            var skipped = 0
            var lastSkipReason: String? = null
            var total = 0
            var indexed = 0

            fun publish(status: String, running: Boolean = true, indeterminate: Boolean = false) {
                IndexingState.update {
                    it.copy(
                        isRunning = running,
                        indexedCount = indexed,
                        totalCount = total,
                        skippedCount = skipped,
                        statusText = status,
                        hasUpdate = true
                    )
                }
                if (running) {
                    updateNotification(status, indexed, total, indeterminate = indeterminate)
                }
            }

            try {
                publish("Aşama 1: Model yükleniyor...", running = true, indeterminate = true)
                if (!clipEngine.initialize()) {
                    val reason = clipEngine.lastError ?: "dosyaları kontrol edin"
                    publish("Model yüklenemedi: $reason", running = false)
                    return@launch
                }

                publish("Aşama 2: Galeri listesi okunuyor...", running = true, indeterminate = true)
                val allPhotos = if (folderUri != null) {
                    galleryRepo.loadTreePhotos(folderUri)
                } else {
                    galleryRepo.loadAllPhotos(category = category)
                }
                total = allPhotos.size
                val existingIds = db.photoEmbeddingDao().getAllIds().toSet()
                indexed = allPhotos.count { it.mediaId in existingIds }

                val toIndex = allPhotos.filter { it.mediaId !in existingIds }
                if (toIndex.isEmpty()) {
                    publish("Seçili kategorideki tüm fotoğraflar zaten indekslenmiş.", running = false)
                    return@launch
                }

                var lastNotifyTime = 0L
                for (photo in toIndex) {
                    if (!isActive) {
                        wasCancelled = true
                        break
                    }

                    val buffer = clipEngine.prepareImageBuffer(photo.contentUri)
                    if (buffer == null) {
                        skipped++
                        lastSkipReason = clipEngine.lastError
                    } else {
                        val vector = clipEngine.encodePreparedBuffer(buffer)
                        if (vector == null) {
                            skipped++
                            lastSkipReason = clipEngine.lastError
                        } else {
                            batch.add(
                                PhotoEmbeddingEntity.fromFloatArray(
                                    photo.mediaId,
                                    photo.contentUri.toString(),
                                    photo.displayName,
                                    photo.dateModified,
                                    vector
                                )
                            )
                            indexed++
                        }
                    }

                    if (batch.size >= 50) {
                        db.photoEmbeddingDao().upsertAll(batch.toList())
                        batch.clear()
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastNotifyTime >= 400L || indexed == total) {
                        lastNotifyTime = now
                        val msg = "Taranıyor: $indexed / $total" +
                            (if (skipped > 0) " (atlanan: $skipped)" else "") +
                            (if (!lastSkipReason.isNullOrBlank() && skipped > 0) "\nSon hata: $lastSkipReason" else "")
                        publish(msg, running = true, indeterminate = false)
                    }
                }
            } catch (_: CancellationException) {
                wasCancelled = true
            } catch (e: Exception) {
                publish("Genel hata: ${e.message ?: e.javaClass.simpleName}", running = false)
            } finally {
                withContext(NonCancellable) {
                    try {
                        if (batch.isNotEmpty()) {
                            db.photoEmbeddingDao().upsertAll(batch.toList())
                            batch.clear()
                        }
                        val currentPhotos = if (folderUri != null) {
                            galleryRepo.loadTreePhotos(folderUri)
                        } else {
                            galleryRepo.loadAllPhotos(category = category)
                        }
                        val savedIds = db.photoEmbeddingDao().getAllIds().toSet()
                        indexed = currentPhotos.count { it.mediaId in savedIds }
                        total = currentPhotos.size
                        val finalMsg = (if (wasCancelled) "Durduruldu. " else "Tamamlandı. ") +
                            "İndekslenen: $indexed / $total (atlanan: $skipped)" +
                            (if (!lastSkipReason.isNullOrBlank() && skipped > 0) "\nSon hata: $lastSkipReason" else "")
                        publish(finalMsg, running = false)
                        showFinishedNotification(finalMsg)
                    } catch (e: Exception) {
                        publish("İndeks kaydedilemedi: ${e.message ?: e.javaClass.simpleName}", running = false)
                    } finally {
                        releaseWakeLock()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock?.isHeld == true) return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LizardFinder::IndexingWakeLock").apply {
            setReferenceCounted(false)
            acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Galeri İndeksleme",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Fotoğraflar ekran kapalıyken indekslenirken ilerlemeyi gösterir."
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        text: String,
        progress: Int,
        max: Int,
        indeterminate: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, IndexingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pctText = if (max > 0) " (%${((progress.toFloat() / max) * 100).toInt()})" else ""
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lizard)
            .setContentTitle("Galeri indeksleniyor$pctText")
            .setContentText(text.lineSequence().firstOrNull() ?: text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max.coerceAtLeast(1), progress.coerceAtLeast(0), indeterminate)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Durdur", stopPending)
            .build()
    }

    private fun updateNotification(text: String, progress: Int, max: Int, indeterminate: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text, progress, max, indeterminate))
    }

    private fun showFinishedNotification(text: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lizard)
            .setContentTitle("İndeksleme durumu")
            .setContentText(text.lineSequence().firstOrNull() ?: text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(FINISHED_NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "lizardfinder_indexing"
        private const val NOTIFICATION_ID = 1001
        private const val FINISHED_NOTIFICATION_ID = 1002
        const val ACTION_START = "com.local.lizardfinder.action.START_INDEXING"
        const val ACTION_STOP = "com.local.lizardfinder.action.STOP_INDEXING"
        const val EXTRA_CATEGORY = "extra_category"
        const val EXTRA_FOLDER_URI = "extra_folder_uri"

        fun start(context: Context, category: GalleryCategory, folderUri: Uri?) {
            val intent = Intent(context, IndexingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CATEGORY, category.name)
                if (folderUri != null) {
                    putExtra(EXTRA_FOLDER_URI, folderUri.toString())
                }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, IndexingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
