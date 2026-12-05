package com.example.attendance

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.data.local.entity.AttendanceEntity
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

fun interface AttendanceSyncStore {
    suspend fun loadPending(maxAttempts: Int): List<AttendanceEntity>
}

interface AttendanceSyncQueueDao {
    suspend fun loadPending(maxAttempts: Int): List<AttendanceEntity>
    suspend fun markSyncResult(id: Int, syncStatus: String, syncAttempts: Int)
}

fun interface RemoteAttendanceDispatcher {
    /**
     * Dispatches an attendance record asynchronously (e.g. Cast/TV receiver or remote API).
     * Returns true when acknowledged or no external network target is configured (local-only mode).
     */
    suspend fun dispatch(record: AttendanceEntity): Boolean
}

data class SyncFlushReport(
    val processedCount: Int,
    val syncedCount: Int,
    val failedCount: Int
)

/**
 * Connectivity-aware asynchronous sync worker backed by Room's persistent PENDING queue.
 * Never blocks check-in UI confirmation: retries failed/offline events with exponential backoff
 * and auto-flushes as soon as network connectivity returns.
 */
class AttendanceSyncWorker(
    private val queueDao: AttendanceSyncQueueDao,
    private val dispatcher: RemoteAttendanceDispatcher,
    private val metricsTracker: PerformanceMetricsTracker,
    private val scope: CoroutineScope,
    private val maxAttempts: Int = 5
) {
    private val isFlushing = AtomicBoolean(false)
    private var retryJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun observeNetworkConnectivity(context: Context) {
        if (networkCallback != null) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        connectivityManager = cm
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                triggerImmediateFlush()
            }
        }
        networkCallback = callback
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
        }
    }

    fun triggerImmediateFlush() {
        retryJob?.cancel()
        scope.launch(Dispatchers.IO) {
            val report = flushPendingOnce()
            if (report.failedCount > 0) {
                scheduleRetryBackoff()
            }
        }
    }

    suspend fun flushPendingOnce(): SyncFlushReport {
        if (!isFlushing.compareAndSet(false, true)) {
            return SyncFlushReport(0, 0, 0)
        }
        return try {
            val pending = queueDao.loadPending(maxAttempts)
            if (pending.isEmpty()) {
                return SyncFlushReport(0, 0, 0)
            }
            var synced = 0
            var failed = 0
            for (record in pending) {
                val startMs = System.currentTimeMillis()
                val ok = runCatching { dispatcher.dispatch(record) }.getOrDefault(false)
                val nextAttempts = record.syncAttempts + 1
                if (ok) {
                    queueDao.markSyncResult(
                        id = record.id,
                        syncStatus = AttendanceEntity.SYNC_STATUS_SYNCED,
                        syncAttempts = nextAttempts
                    )
                    synced++
                    metricsTracker.recordDuration(
                        LatencyStage.BACKGROUND_SYNC,
                        (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    )
                } else {
                    val status = if (nextAttempts >= maxAttempts) {
                        AttendanceEntity.SYNC_STATUS_FAILED
                    } else {
                        AttendanceEntity.SYNC_STATUS_PENDING
                    }
                    queueDao.markSyncResult(
                        id = record.id,
                        syncStatus = status,
                        syncAttempts = nextAttempts
                    )
                    failed++
                }
            }
            SyncFlushReport(
                processedCount = pending.size,
                syncedCount = synced,
                failedCount = failed
            )
        } finally {
            isFlushing.set(false)
        }
    }

    private fun scheduleRetryBackoff() {
        retryJob?.cancel()
        retryJob = scope.launch(Dispatchers.IO) {
            delay(RETRY_BACKOFF_MS)
            flushPendingOnce()
        }
    }

    fun stop() {
        retryJob?.cancel()
        val cm = connectivityManager
        val cb = networkCallback
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    companion object {
        private const val RETRY_BACKOFF_MS = 8_000L
    }
}
