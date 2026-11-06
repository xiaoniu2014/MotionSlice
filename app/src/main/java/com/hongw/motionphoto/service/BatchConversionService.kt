package com.hongw.motionphoto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import com.hongw.motionphoto.media.ClipMuxer
import com.hongw.motionphoto.media.CoverProcessor
import com.hongw.motionphoto.media.MediaStoreSaver
import com.hongw.motionphoto.packaging.MotionPhotoPackager
import com.hongw.motionphoto.planning.BatchPlanner
import com.hongw.motionphoto.planning.TimeRange
import com.hongw.motionphoto.ui.MainActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class BatchConversionService : Service() {
    companion object {
        const val ACTION_START = "com.hongw.motionphoto.BATCH_START"
        const val ACTION_CANCEL = "com.hongw.motionphoto.BATCH_CANCEL"
        const val ACTION_UPDATE = "com.hongw.motionphoto.BATCH_UPDATE"
        const val EXTRA_VIDEO_URIS = "batch_video_uris"
        const val EXTRA_KEEP_AUDIO = "batch_keep_audio"

        @Volatile var snapshot = ConversionSnapshot()
            private set
    }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false
    private val notificationId = 4103
    private val channelId = "batch_motion_photo_conversion"

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channelId, "批量实况照片转换", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            publish(snapshot.copy(state = ConversionState.CANCELLED, stage = "正在取消…"))
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || snapshot.state == ConversionState.RUNNING) return START_NOT_STICKY
        val uris = intent.getStringArrayListExtra(EXTRA_VIDEO_URIS).orEmpty()
            .map(Uri::parse).distinct().take(BatchPlanner.MAX_ITEMS)
        val keepAudio = intent.getBooleanExtra(EXTRA_KEEP_AUDIO, false)
        if (uris.isEmpty()) {
            publish(ConversionSnapshot(state = ConversionState.FAILED, message = "没有可转换的视频"))
            stopSelf(startId)
            return START_NOT_STICKY
        }
        cancelled = false
        snapshot = ConversionSnapshot(
            state = ConversionState.RUNNING,
            total = uris.size,
            stage = "正在准备批量转换…"
        )
        startForeground(notificationId, notification(snapshot))
        publish(snapshot)
        worker.execute { convert(startId, uris, keepAudio) }
        return START_NOT_STICKY
    }

    private fun convert(startId: Int, uris: List<Uri>, keepAudio: Boolean) {
        val workDir = File(cacheDir, "batch_motion_jobs/${UUID.randomUUID()}")
        try {
            workDir.mkdirs()
            var success = 0
            var failed = 0
            var lastError = ""
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            uris.forEachIndexed { index, uri ->
                if (cancelled) throw InterruptedException("用户取消转换")
                val current = index + 1
                publish(
                    snapshot.copy(
                        progress = index * 100 / uris.size,
                        current = current,
                        success = success,
                        failed = failed,
                        stage = "正在转换第 $current/${uris.size} 个视频"
                    )
                )
                val clip = File(workDir, "clip_$current.mp4")
                val cover = File(workDir, "cover_$current.jpg")
                val motion = File(workDir, "motion_$current.jpg")
                try {
                    val info = ClipMuxer.readVideoInfo(this, uri)
                    val outputDuration = BatchPlanner.outputDurationUs(info.durationUs)
                    ClipMuxer.mux(this, uri, TimeRange(0, outputDuration), clip, info.rotation, keepAudio)
                    val rotated = info.rotation == 90 || info.rotation == 270
                    val width = if (rotated) info.height else info.width
                    val height = if (rotated) info.width else info.height
                    CoverProcessor.createJpegFromVideoFile(clip, width, height, cover)
                    MotionPhotoPackager.packageFile(cover, clip, motion)
                    val name = "BATCHLIVE_${timestamp}_${current.toString().padStart(3, '0')}_MP.jpg"
                    MediaStoreSaver.save(this, motion, name)
                    success++
                } catch (error: Throwable) {
                    failed++
                    lastError = error.message ?: error.javaClass.simpleName
                } finally {
                    clip.delete()
                    cover.delete()
                    motion.delete()
                }
                publish(
                    snapshot.copy(
                        progress = current * 100 / uris.size,
                        current = current,
                        success = success,
                        failed = failed,
                        stage = "已完成 $current/${uris.size}"
                    )
                )
            }
            val state = if (success > 0) ConversionState.COMPLETED else ConversionState.FAILED
            val message = when {
                failed == 0 -> "已保存 $success 张实况照片到相册「视频实况」；声音：${if (keepAudio) "已保留" else "已关闭"}"
                success > 0 -> "$success 张成功，$failed 张失败；声音：${if (keepAudio) "已保留" else "已关闭"}。最后错误：$lastError"
                else -> lastError.ifBlank { "批量转换失败" }
            }
            publish(snapshot.copy(state = state, progress = 100, stage = "批量转换完成", message = message))
        } catch (_: InterruptedException) {
            publish(snapshot.copy(state = ConversionState.CANCELLED, stage = "已取消", message = "已取消剩余任务"))
        } catch (error: Throwable) {
            publish(snapshot.copy(
                state = ConversionState.FAILED,
                stage = "批量转换失败",
                message = error.message ?: error.javaClass.simpleName
            ))
        } finally {
            workDir.deleteRecursively()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun publish(value: ConversionSnapshot) {
        snapshot = value
        sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(ConversionService.EXTRA_STATE, value.state.name)
            putExtra(ConversionService.EXTRA_PROGRESS, value.progress)
            putExtra(ConversionService.EXTRA_CURRENT, value.current)
            putExtra(ConversionService.EXTRA_TOTAL, value.total)
            putExtra(ConversionService.EXTRA_SUCCESS, value.success)
            putExtra(ConversionService.EXTRA_FAILED, value.failed)
            putExtra(ConversionService.EXTRA_STAGE, value.stage)
            putExtra(ConversionService.EXTRA_MESSAGE, value.message)
        })
        if (value.state == ConversionState.RUNNING) {
            getSystemService(NotificationManager::class.java).notify(notificationId, notification(value))
        }
    }

    private fun notification(value: ConversionSnapshot): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("正在批量制作实况照片")
            .setContentText(value.stage.ifBlank { "正在准备…" })
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setOnlyAlertOnce(true)
            .setOngoing(value.state == ConversionState.RUNNING)
            .setProgress(100, value.progress, value.total == 0)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
