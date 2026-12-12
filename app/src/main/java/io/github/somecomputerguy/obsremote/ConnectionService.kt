package io.github.somecomputerguy.obsremote
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: ConnectionManager
    private var lastText: String? = null
    private var startGen = -1
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        manager = ConnectionManager.get(applicationContext)
        startGen = manager.generationSnapshot()
        createChannel()
        val text = currentText()
        startForegroundWith(buildNotification(text), text)
        scope.launch { manager.connection.collect { refresh() } }
        scope.launch { manager.scenes.collect { refresh() } }
        scope.launch { manager.draft.collect { refresh() } }
        scope.launch { manager.savedSettings.collect { refresh() } }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startGen = manager.generationSnapshot()
        if (intent?.action == ACTION_DISCONNECT) {
            val gen = intent.getIntExtra(EXTRA_CONNECT_GEN, -1)
            if (gen < 0 || gen == manager.generationSnapshot()) { manager.disconnectByUser(); stopSelf(startId); return START_NOT_STICKY }
        }
        val text = currentText(); startForegroundWith(buildNotification(text), text)
        if (!manager.shouldBeConnected.value) stopSelf(startId)
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        scope.cancel()
        manager.onServiceDestroyed(startGen)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }
    private fun currentText(): String = notificationLine(manager.currentHost(), manager.scenes.value.programScene, manager.connection.value)
    private fun refresh() {
        try {
            if (!manager.shouldBeConnected.value) return
            val text = currentText()
            if (text == lastText) return
            val nm = getSystemService(NotificationManager::class.java)
            val shown = nm?.activeNotifications?.any { it.id == NOTIFICATION_ID } == true
            if (shown) { lastText = text; nm.notify(NOTIFICATION_ID, buildNotification(text)) }
            else startForegroundWith(buildNotification(text), text)
        } catch (e: Exception) { }
    }
    private fun startForegroundWith(notification: Notification, text: String) {
        lastText = text
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
    }
    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val disconnectPi = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT).putExtra(EXTRA_CONNECT_GEN, manager.generationSnapshot()), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text).setContentIntent(openPi).setOngoing(true)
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
        private const val EXTRA_CONNECT_GEN = "io.github.somecomputerguy.obsremote.extra.CONNECT_GEN"
        private const val CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
    }
}
