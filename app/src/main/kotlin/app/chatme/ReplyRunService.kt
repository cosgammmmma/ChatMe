package app.chatme

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.chatme.data.LoopPhase
import app.chatme.data.LoopStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

internal const val EXTRA_REPLY_ID = "app.chatme.replyId"
internal const val EXTRA_REPLY_SESSION = "app.chatme.replySession"
internal const val REPLY_CHANNEL = "reply_progress"
private const val REPLY_NOTIFICATION = 1

class ReplyRunService : Service() {
    private val scope = MainScope()
    private var observer: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java)!! }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        observer?.cancel()
        val admission = (application as ChatMeApp).db.admission
        // Even if the reply already finished, satisfy the foreground start contract before stopping.
        val run = admission.active.value?.takeIf { it.replyId == intent?.getStringExtra(EXTRA_REPLY_ID) }
        manager.createNotificationChannel(NotificationChannel(REPLY_CHANNEL, "回复进度", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(this, MainActivity::class.java)
            .putExtra(EXTRA_REPLY_ID, run?.replyId).putExtra(EXTRA_REPLY_SESSION, run?.session)
        val click = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
        var shown = (run?.loopStatus?.value ?: LoopStatus()) to (run != null && admission.approval.value?.run === run)
        try {
            startForeground(REPLY_NOTIFICATION, notification(click, shown.first, shown.second))
        } catch (e: IllegalStateException) {
            android.util.Log.w("ReplyRunService", "Foreground promotion denied", e)
            finishRun(startId)
            return START_NOT_STICKY
        }
        if (run == null) {
            finishRun(startId)
            return START_NOT_STICKY
        }
        observer = scope.launch {
            combine(admission.active, run.loopStatus, admission.approval) { active, status, approval ->
                if (active === run) status to (approval?.run === run) else null
            }.takeWhile { it != null }.collect { progress ->
                if (progress == shown || progress == null) return@collect
                if (Build.VERSION.SDK_INT < 33 ||
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                    manager.notify(REPLY_NOTIFICATION, notification(click, progress.first, progress.second))
                    shown = progress
                }
            }
            finishRun(startId)
        }
        return START_NOT_STICKY
    }

    private fun notification(click: PendingIntent, status: LoopStatus, waiting: Boolean): Notification {
        val phase = if (waiting) "等待工具授权" else when (status.phase) {
            LoopPhase.PLANNING -> "规划中"
            LoopPhase.EXECUTING -> "执行中"
            LoopPhase.STEERED -> "已接收插话"
            LoopPhase.DELIVERING -> "生成回复中"
        }
        val queued = if (status.queuedSteers > 0) " · ${status.queuedSteers} 条插话待处理" else ""
        val builder = Notification.Builder(this, REPLY_CHANNEL)
            .setSmallIcon(R.drawable.ic_reply_progress)
            .setContentTitle("恰米 · 回复进行中")
            .setContentText("$phase · 第 ${status.roundIndex} 轮 · ${status.completedSteps}/${status.maxSteps} 步$queued")
            .setProgress(status.maxSteps, status.completedSteps, false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(click).setOngoing(true).setOnlyAlertOnce(true)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    private fun finishRun(startId: Int? = null) {
        observer?.cancel()
        if (startId != null && !stopSelfResult(startId)) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (startId == null) stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = finishRun()

    override fun onTimeout(startId: Int, fgsType: Int) = finishRun()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
