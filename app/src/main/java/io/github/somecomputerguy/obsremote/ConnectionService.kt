package io.github.somecomputerguy.obsremote
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.security.MessageDigest
internal fun disconnectIntentStale(intentToken: Long, intentFingerprint: String?, currentToken: Long, currentFingerprint: String): Boolean =
    intentToken != currentToken || intentFingerprint != currentFingerprint
internal fun sessionFingerprintFor(url: String?): String =
    MessageDigest.getInstance("SHA-256").digest((url ?: "").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
internal fun notificationPostStale(capturedToken: Long, capturedText: String, capturedFingerprint: String, currentToken: Long, currentText: String, currentFingerprint: String, stopped: Boolean): Boolean =
    stopped || capturedToken != currentToken || capturedText != currentText || capturedFingerprint != currentFingerprint
internal fun isNotificationActive(activeIds: List<Int>, notificationId: Int): Boolean = notificationId in activeIds
private data class SessionSnapshot(val token: Long, val fingerprint: String, val text: String)
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: ConnectionManager
    @Volatile private var stopped = false
    @Volatile private var lastStartId = 0
    @Volatile private var disconnectToken = 0L
    private val sessionLock = Any()
    private var lastText: String? = null
    private var lastFingerprint: String? = null
    private var lastToken = -1L
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        manager = ConnectionManager.get(applicationContext)
        createChannel()
        postForegroundNow()
        scope.launch {
            manager.shouldBeConnected.collect { connected ->
                if (!connected && !manager.shouldBeConnected.value) {
                    stopped = true; stopForegroundCompat()
                    if (lastStartId == 0) stopSelf() else stopSelf(lastStartId)
                }
            }
        }
        scope.launch {
            combine(manager.connection, manager.scenes, manager.draft, manager.savedSettings) { _, _, _, _ -> Unit }
                .collect {
                    var posted = false
                    var attempt = 0
                    while (!posted && attempt < 3 && !stopped) {
                        attempt++
                        val snap = sessionSnapshot()
                        if (snap.token == lastToken && snap.text == lastText && snap.fingerprint == lastFingerprint) { posted = true; break }
                        val notification = try { buildNotification(snap) } catch (e: Exception) { Log.w(TAG, "notification build failed", e); null }
                        if (notification == null) { if (attempt < 3) delay(500); continue }
                        val cur = sessionSnapshot()
                        if (notificationPostStale(snap.token, snap.text, snap.fingerprint, cur.token, cur.text, cur.fingerprint, stopped)) return@collect
                        posted = try {
                            val nm = getSystemService(NotificationManager::class.java)
                            // activeNotifications is a blocking binder call: keep it (and the
                            // id scan) off the main thread that handles startForeground deadlines.
                            val alreadyPosted = withContext(Dispatchers.IO) {
                                isNotificationActive(nm?.activeNotifications?.map { it.id } ?: emptyList(), NOTIFICATION_ID)
                            }
                            if (alreadyPosted) nm?.notify(NOTIFICATION_ID, notification)
                            else startForegroundWith(notification)
                            true
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) { Log.w(TAG, "notification post failed", e); false }
                        if (posted) { lastText = snap.text; lastFingerprint = snap.fingerprint; lastToken = snap.token }
                        else if (attempt < 3) delay(500)
                    }
                }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_DISCONNECT) {
            val snap = sessionSnapshot()
            if (disconnectIntentStale(intent.getLongExtra(EXTRA_DISCONNECT_TOKEN, -1L), intent.getStringExtra(EXTRA_DISCONNECT_FINGERPRINT), snap.token, snap.fingerprint)) {
                if (!manager.shouldBeConnected.value) { stopped = true; stopForegroundCompat(); stopSelf(startId) }
                return START_NOT_STICKY
            }
            if (sessionFingerprint() != snap.fingerprint) return START_NOT_STICKY
            stopped = true
            manager.disconnectByUser(); stopSelf(startId); return START_NOT_STICKY
        }
        synchronized(sessionLock) { disconnectToken++ }
        val wantConnected = manager.shouldBeConnected.value
        stopped = !wantConnected
        postForegroundNow()
        if (!wantConnected) { stopForegroundCompat(); stopSelf(startId) }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        stopped = true
        scope.cancel()
        stopForegroundCompat()
        super.onDestroy()
    }
    private fun currentText(): String = notificationLine(manager.currentHost(), manager.scenes.value.programScene, manager.connection.value)
    private fun sessionFingerprint(): String = sessionFingerprintFor(manager.currentTarget()?.url)
    private fun sessionSnapshot(): SessionSnapshot = synchronized(sessionLock) {
        SessionSnapshot(disconnectToken, sessionFingerprint(), currentText())
    }
    private fun postForegroundNow() {
        try {
            val snap = sessionSnapshot()
            startForegroundWith(buildNotification(snap))
            lastText = snap.text; lastFingerprint = snap.fingerprint; lastToken = snap.token
        } catch (e: Exception) { Log.w(TAG, "foreground notification failed", e) }
    }
    private fun startForegroundWith(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
    }
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }
    private fun buildNotification(snap: SessionSnapshot): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val disconnectPi = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT).putExtra(EXTRA_DISCONNECT_TOKEN, snap.token).putExtra(EXTRA_DISCONNECT_FINGERPRINT, snap.fingerprint), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(snap.text).setContentIntent(openPi).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notification).setContentTitle("OBS Remote: connected").build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notification), getString(R.string.disconnect), disconnectPi).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }
    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_connection), NotificationManager.IMPORTANCE_LOW)
        channel.setSound(null, null); channel.enableVibration(false)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }
    companion object {
        const val ACTION_DISCONNECT = "io.github.somecomputerguy.obsremote.action.DISCONNECT"
        private const val EXTRA_DISCONNECT_TOKEN = "io.github.somecomputerguy.obsremote.extra.DISCONNECT_TOKEN"
        private const val EXTRA_DISCONNECT_FINGERPRINT = "io.github.somecomputerguy.obsremote.extra.DISCONNECT_FINGERPRINT"
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
        private const val TAG = "OBSRemoteService"
    }
}
