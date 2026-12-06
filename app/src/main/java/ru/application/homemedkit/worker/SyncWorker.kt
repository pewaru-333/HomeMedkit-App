@file:OptIn(ExperimentalSerializationApi::class)

package ru.application.homemedkit.worker

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import ru.application.homemedkit.data.MedicineDatabase
import ru.application.homemedkit.data.dto.Medicine
import ru.application.homemedkit.network.Network
import ru.application.homemedkit.network.models.auth.BackupData
import ru.application.homemedkit.network.models.auth.FileMetadata
import ru.application.homemedkit.utils.MimeType
import ru.application.homemedkit.utils.SYNC_MODE
import ru.application.homemedkit.utils.di.Preferences
import ru.application.homemedkit.utils.enums.SyncMode
import ru.application.homemedkit.utils.extensions.md5
import java.io.File

class SyncWorker(val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val imageTransfers = Semaphore(3)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val mode = when (val name = inputData.getString(SYNC_MODE)) {
            null -> SyncMode.AUTO
            else -> SyncMode.valueOf(name)
        }

        try {
            when (mode) {
                SyncMode.FORCE_DOWNLOAD -> download()
                SyncMode.FORCE_UPLOAD, SyncMode.AUTO -> {
                    val local = File.createTempFile("medicines-", ".json", context.cacheDir)
                    try {
                        val remote = coroutineScope {
                            val metadata = if (mode == SyncMode.AUTO) {
                                async { Network.Yandex.getFileMetadata(BACKUP_PATH) }
                            } else {
                                null
                            }

                            serializeData(local)
                            metadata?.await()
                        }

                        if (remote != null && local.md5().equals(remote.md5, ignoreCase = true)) {
                            return@withContext Result.success()
                        }

                        if (remote != null && remote.modified > Preferences.lastSyncMillis) download()
                        else upload(local)
                    } finally {
                        local.delete()
                    }
                }
            }

            Preferences.updateSyncMillis()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure()
        }
    }

    private suspend fun upload(file: File) {
        val images = localImages()
        val uploadList = if (images.isEmpty()) emptyList() else imagesToUpload(images)
        val totalUploadSize = file.length() + uploadList.sumOf(File::length)
        val availableSpace = Network.Yandex.getAvailableSpace()
        if (availableSpace < 0L) {
            throw IOException()
        }
        if (availableSpace < totalUploadSize + 1024 * 1024L) {
            throw IOException()
        }

        Network.Yandex.createFolder("/homemeds")
        Network.Yandex.createFolder("/homemeds/data")
        if (uploadList.isNotEmpty()) {
            Network.Yandex.createFolder("/homemeds/images")
            uploadImages(uploadList)
        }
        Network.Yandex.uploadFile(BACKUP_PATH, file)
    }

    private suspend fun imagesToUpload(images: Array<out File>): List<File> {
        val remoteImages = Network.Yandex.getImagesMetadata().associateBy(FileMetadata::name)

        return images.filter { image ->
            (val md5, val modified) = remoteImages[image.name]?.mapper() ?: return@filter true

            image.lastModified() > modified && !image.md5().equals(md5, ignoreCase = true)
        }
    }

    private suspend fun uploadImages(uploadList: List<File>) {
        coroutineScope {
            uploadList.map { file ->
                async {
                    imageTransfers.withPermit {
                        Network.Yandex.uploadFile("/homemeds/images/${file.name}", file)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun downloadImages() {
        val remoteImages = Network.Yandex.getImagesMetadata()
        val localByName = localImages().associateBy { it.name }

        val downloadList = remoteImages.filter { image ->
            val name = image.name ?: return@filter false
            val localFile = localByName[name] ?: return@filter true
            (val md5, val modified) = image.mapper()

            modified > localFile.lastModified() && !localFile.md5().equals(md5, ignoreCase = true)
        }

        coroutineScope {
            downloadList.map { image ->
                async {
                    val name = image.name ?: return@async
                    if (name.isEmpty() || name == "." || name == ".." || File(name).name != name) {
                        throw IOException()
                    }
                    val file = File(context.filesDir, name)

                    imageTransfers.withPermit {
                        Network.Yandex.downloadFile("/homemeds/images/$name", file)
                        file.setLastModified(image.mapper().modified)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun download() = withContext(Dispatchers.IO) {
        val file = File.createTempFile("medicines-download-", ".json", context.cacheDir)
        (val version, val data) = try {
            Network.Yandex.downloadFile(BACKUP_PATH, file)
            file.inputStream().use { Json.decodeFromStream<BackupData<List<Medicine>>>(it) }
        } finally {
            file.delete()
        }

        val database = MedicineDatabase.getInstance(context)
        if (version > database.openHelper.readableDatabase.version) {
            throw IOException()
        }

        downloadImages()
        database.medicineDAO().syncMedicines(data)
    }

    private fun localImages(): Array<out File> {
        val mimeTypeMap = MimeTypeMap.getSingleton()

        return context.filesDir.listFiles { file ->
            mimeTypeMap.getMimeTypeFromExtension(file.extension)?.startsWith(MimeType.IMAGES) == true
        }.orEmpty()
    }

    private suspend fun serializeData(file: File) {
        val database = MedicineDatabase.getInstance(context)
        val backup = BackupData(
            version = database.openHelper.readableDatabase.version,
            data = database.medicineDAO().getAll()
        )

        file.outputStream().buffered().use { Json.encodeToStream(backup, it) }
    }

    private companion object {
        private const val BACKUP_PATH = "/homemeds/data/medicines.json"
    }
}