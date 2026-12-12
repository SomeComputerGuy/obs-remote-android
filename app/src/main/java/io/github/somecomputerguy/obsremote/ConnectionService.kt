package io.github.somecomputerguy.obsremote
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: ConnectionManager
    @Volatile private var stopped = false
    private var lastText: String? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        manager = ConnectionManager.get(applicationContext)
        createChannel()
        val text = currentText()
        startForegroundWith(buildNotification(text)); lastText = text
        scope.launch {
            manager.shouldBeConnected.collect { connected ->
                if (!connected && !manager.shouldBeConnected.value) { stopped = true; stopForegroundCompat(); stopSelf() }
            }
        }
        scope.launch {
            combine(manager.connection, manager.scenes, manager.draft, manager.savedSettings) { _, _, _, _ -> currentText() }
                .distinctUntilChanged()
                .collect { text ->
                    if (text == lastText || stopped) return@collect
                    val notification = withContext(Dispatchers.Default) {
                        try { buildNotification(text) } catch (e: Exception) { null }
                    } ?: return@collect
                    if (stopped) return@collect
                    val updated = try {
                        val nm = getSystemService(NotificationManager::class.java)
                        if (nm?.activeNotifications?.any { it.id == NOTIFICATION_ID } == true) nm.notify(NOTIFICATION_ID, notification)
                        else startForegroundWith(notification)
                        true
                    } catch (e: Exception) { false }
                    if (updated) lastText = text
                }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            stopped = true
            manager.disconnectByUser(); stopSelf(startId); return START_NOT_STICKY
        }
        val wantConnected = manager.shouldBeConnected.value
        stopped = !wantConnected
        val text = currentText()
        startForegroundWith(buildNotification(text)); lastText = text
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
    private fun startForegroundWith(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
    }
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }
    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val disconnectPi = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text).setContentIntent(openPi).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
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
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
    }
}
