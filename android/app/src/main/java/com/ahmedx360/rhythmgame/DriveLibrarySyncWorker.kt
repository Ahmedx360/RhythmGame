package com.ahmedx360.rhythmgame

import android.content.Context
import android.net.Uri
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.IOException

/**
 * Best-effort background refresh of the persisted Google Drive folder.
 * WorkManager handles battery/network scheduling and retries transient failures.
 */
class DriveLibrarySyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {
    override fun doWork(): Result {
        val savedUri = applicationContext
            .getSharedPreferences(DriveLibraryCache.SOURCE_PREFERENCES, Context.MODE_PRIVATE)
            .getString(DriveLibraryCache.LIBRARY_URI_KEY, null)
            ?: return Result.success()

        return try {
            DriveLibraryCache.sync(applicationContext, Uri.parse(savedUri))
            Result.success()
        } catch (_: SecurityException) {
            // User revoked access or moved/deleted the selected folder. Reconnect in Collection.
            Result.failure()
        } catch (_: IOException) {
            Result.retry()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
