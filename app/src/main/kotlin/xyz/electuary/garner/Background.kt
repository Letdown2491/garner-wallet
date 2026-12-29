package xyz.electuary.garner

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import xyz.electuary.WalletException

class GarnerApp : Application() {
    val repo by lazy { WalletRepo(this) }
    val cash by lazy { Cash(this, repo) }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("payments", "Payments", NotificationManager.IMPORTANCE_DEFAULT)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        if (repo.notifies) SyncWorker.schedule(this, repo.checks)
    }
}

/** Looks for payments as often as the owner chose. The wallet stays locked, so it needs nobody's fingerprint. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as GarnerApp).repo
        val before = repo.view.value ?: return Result.success()  // no wallet yet
        val known = before.history.map { it.txid }.toSet()
        val sync = repo.startSync()
        try {
            sync.await()
        } catch (e: CancellationException) {
            sync.cancel()  // Android wants the work to stop
            throw e
        } catch (e: WalletException) {
            return Result.retry()
        }
        val received = repo.view.value?.history.orEmpty().filter { it.txid !in known && it.net > 0 }
        // Until it's in a block, a payment is only a server's word.
        if (received.isNotEmpty()) notify(received.sumOf { it.net }, received.all { it.height != null })
        return Result.success()
    }

    private fun notify(grains: Long, confirmed: Boolean) {
        val open = Intent(applicationContext, MainActivity::class.java)
        val notification = Notification.Builder(applicationContext, "payments")
            .setSmallIcon(R.drawable.notify)
            .setContentTitle(if (confirmed) "Payment received" else "Payment on its way")
            .apply {
                val repo = (applicationContext as GarnerApp).repo
                if (!repo.hidden) setContentText("${repo.unit.format(grains.toULong())} ${repo.unit.label}")
            }
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(applicationContext, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        applicationContext.getSystemService(NotificationManager::class.java).notify(1, notification)
    }

    companion object {
        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork("sync")
        }

        fun schedule(context: Context, checks: Checks) {
            if (checks == Checks.OFF) return stop(context)
            val request = PeriodicWorkRequestBuilder<SyncWorker>(checks.minutes, TimeUnit.MINUTES)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .build()
            // UPDATE keeps the schedule's place, but takes a new interval.
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}

/**
 * Follows moves between pockets while the app is closed, every few minutes until none is waiting.
 * Asking the mint how a move is doing needs no keys, so this needs nobody's fingerprint either.
 * Only claiming the cash does, so it says when the cash is ready.
 */
class CashWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as GarnerApp
        val ready = app.cash.track()
        if (ready.isNotEmpty() && app.repo.notifies) notify(ready.sumOf { it.grains.toLong() }.toULong())
        if (app.cash.view.value.waiting.isNotEmpty()) schedule(applicationContext)
        return Result.success()
    }

    private fun notify(grains: ULong) {
        val repo = (applicationContext as GarnerApp).repo
        val open = Intent(applicationContext, MainActivity::class.java)
        val notification = Notification.Builder(applicationContext, "payments")
            .setSmallIcon(R.drawable.notify)
            .setContentTitle("Your cash is ready")
            .setContentText(if (repo.hidden) "Open Garner to add it to Cash" else "Open Garner to add ${repo.unit.format(grains)} ${repo.unit.label} to Cash")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(applicationContext, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        applicationContext.getSystemService(NotificationManager::class.java).notify(2, notification)
    }

    companion object {
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<CashWorker>()
                .setInitialDelay(10, TimeUnit.MINUTES)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("cash", ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** While the app is open, follow moves between pockets every so often. */
suspend fun followMoves(cash: Cash) {
    while (true) {
        if (cash.view.value.waiting.isNotEmpty()) cash.track()
        delay(20_000)
    }
}

/** While the app is open, look for sent cash that's been claimed. More often while its code is on screen. */
suspend fun followClaims(cash: Cash, showing: Flow<Boolean>) = showing.distinctUntilChanged().collectLatest { onScreen ->
    while (true) {
        if (cash.view.value.unclaimed.isNotEmpty()) cash.checkClaims()
        delay(if (onScreen) 5_000 else 20_000)
    }
}

// A redirect could send the wallet to a server nobody chose.
internal val http by lazy {
    OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
}

/** The largest message an honest server sends is far smaller. */
private const val MAX_MESSAGE = 1 shl 20

/** One connection to a server's live stream. The flow ends when the connection does. */
private fun connection(server: String): Flow<ByteArray> = callbackFlow {
    val url = server.trimEnd('/').replaceFirst("http", "ws") + "/v1/stream"
    val request = Request.Builder().url(url).header("User-Agent", "electuary").build()
    val socket = http.newWebSocket(request, object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // One that sends too much, or too fast to keep up with, is dropped.
            if (bytes.size > MAX_MESSAGE || trySend(bytes.toByteArray()).isFailure) close()
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            close()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            close()
        }
    })
    awaitClose { socket.cancel() }
}.buffer(256)

/** Follow a server's live stream until cancelled, reconnecting when it drops. */
suspend fun followLive(repo: WalletRepo) {
    while (true) {
        try {
            connection(repo.servers.random()).collect(repo::onStreamMessage)
        } catch (e: WalletException) {
            // A bad message. Try again with a new connection, maybe to another server.
        }
        delay(Random.nextLong(2_000, 10_000))
    }
}
