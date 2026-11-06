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
import com.hongw.motionphoto.planning.SegmentPlanner
import com.hongw.motionphoto.ui.MainActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

enum class ConversionState { IDLE, RUNNING, COMPLETED, FAILED, CANCELLED }

data class ConversionSnapshot(
    val state: ConversionState = ConversionState.IDLE,
    val progress: Int = 0,
    val current: Int = 0,
    val total: Int = 0,
    val success: Int = 0,
    val failed: Int = 0,
    val stage: String = "",
    val message: String = ""
)

class ConversionService : Service() {
    companion object {
        const val ACTION_START = "com.hongw.motionphoto.START"
        const val ACTION_CANCEL = "com.hongw.motionphoto.CANCEL"
        const val ACTION_UPDATE = "com.hongw.motionphoto.UPDATE"
        const val EXTRA_VIDEO_URI = "video_uri"
        const val EXTRA_COVER_URI = "cover_uri"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_KEEP_AUDIO = "keep_audio"
        const val EXTRA_STATE = "state"
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_CURRENT = "current"
        const val EXTRA_TOTAL = "total"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_FAILED = "failed"
        const val EXTRA_STAGE = "stage"
        const val EXTRA_MESSAGE = "message"

        @Volatile var snapshot = ConversionSnapshot()
            private set
    }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false
    private val notificationId = 4102
    private val channelId = "motion_photo_conversion"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            publish(snapshot.copy(state = ConversionState.CANCELLED, stage = "正在取消…"))
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || snapshot.state == ConversionState.RUNNING) return START_NOT_STICKY

        val video = intent.getStringExtra(EXTRA_VIDEO_URI)?.let(Uri::parse)
        val cover = intent.getStringExtra(EXTRA_COVER_URI)?.let(Uri::parse)
        val seconds = intent.getIntExtra(EXTRA_SECONDS, 3)
        val keepAudio = intent.getBooleanExtra(EXTRA_KEEP_AUDIO, false)
        if (video == null) {
            publish(ConversionSnapshot(state = ConversionState.FAILED, message = "所选视频不存在"))
            stopSelf(startId)
            return START_NOT_STICKY
        }
        cancelled = false
        snapshot = ConversionSnapshot(state = ConversionState.RUNNING, stage = "正在准备…")
        startForeground(notificationId, notification(snapshot))
        publish(snapshot)
        worker.execute { convert(startId, video, cover, seconds, keepAudio) }
        return START_NOT_STICKY
    }

    private fun convert(startId: Int, videoUri: Uri, coverUri: Uri?, seconds: Int, keepAudio: Boolean) {
        val workDir = File(cacheDir, "motion_photo_jobs/${UUID.randomUUID()}")
        try {
            workDir.mkdirs()
            val info = ClipMuxer.readVideoInfo(this, videoUri)
            val ideal = SegmentPlanner.idealBoundaries(info.durationUs, seconds * 1_000_000L)
            val snapped = ClipMuxer.snapToKeyframes(this, videoUri, ideal)
            val ranges = SegmentPlanner.fromBoundaries(snapped)
            require(ranges.isNotEmpty()) { "无法计算视频片段" }

            val rotated = info.rotation == 90 || info.rotation == 270
            val coverWidth = if (rotated) info.height else info.width
            val coverHeight = if (rotated) info.width else info.height
            val customCoverFile = coverUri?.let {
                File(workDir, "custom_cover.jpg").also { file ->
                    publish(snapshot.copy(total = ranges.size, stage = "正在处理自定义封面…"))
                    CoverProcessor.createJpeg(this, it, coverWidth, coverHeight, file)
                }
            }

            var success = 0
            var failed = 0
            var lastError = ""
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            ranges.forEachIndexed { index, range ->
                if (cancelled) throw InterruptedException("用户取消转换")
                val current = index + 1
                val baseProgress = index * 100 / ranges.size
                publish(
                    snapshot.copy(
                        current = current,
                        total = ranges.size,
                        progress = baseProgress,
                        success = success,
                        failed = failed,
                        stage = "正在生成第 $current/${ranges.size} 张实况照片"
                    )
                )
                val clip = File(workDir, "clip_$current.mp4")
                val motion = File(workDir, "motion_$current.jpg")
                val segmentCover = customCoverFile ?: File(workDir, "auto_cover_$current.jpg")
                try {
                    ClipMuxer.mux(this, videoUri, range, clip, info.rotation, keepAudio)
                    if (customCoverFile == null) {
                        CoverProcessor.createJpegFromVideoFile(
                            clip,
                            coverWidth,
                            coverHeight,
                            segmentCover
                        )
                    }
                    MotionPhotoPackager.packageFile(segmentCover, clip, motion)
                    val name = "VIDLIVE_${timestamp}_${current.toString().padStart(3, '0')}_MP.jpg"
                    MediaStoreSaver.save(this, motion, name)
                    success++
                } catch (error: Throwable) {
                    failed++
                    lastError = error.message ?: error.javaClass.simpleName
                } finally {
                    clip.delete()
                    motion.delete()
                    if (customCoverFile == null) segmentCover.delete()
                }
                publish(
                    snapshot.copy(
                        current = current,
                        total = ranges.size,
                        progress = current * 100 / ranges.size,
                        success = success,
                        failed = failed,
                        stage = "已完成 $current/${ranges.size}"
                    )
                )
            }
            val finalState = if (success > 0) ConversionState.COMPLETED else ConversionState.FAILED
            val finalMessage = when {
                failed == 0 -> "已保存到相册「视频实况」；声音：${if (keepAudio) "已保留" else "已关闭"}"
                success > 0 -> "$success 张成功，$failed 张失败；声音：${if (keepAudio) "已保留" else "已关闭"}。最后错误：$lastError"
                else -> lastError.ifBlank { "转换失败" }
            }
            publish(snapshot.copy(state = finalState, progress = 100, message = finalMessage, stage = "转换完成"))
        } catch (_: InterruptedException) {
            publish(snapshot.copy(state = ConversionState.CANCELLED, message = "转换已取消", stage = "已取消"))
        } catch (error: Throwable) {
            publish(
                snapshot.copy(
                    state = ConversionState.FAILED,
                    message = error.message ?: error.javaClass.simpleName,
                    stage = "转换失败"
                )
            )
        } finally {
            workDir.deleteRecursively()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun publish(value: ConversionSnapshot) {
        snapshot = value
        val intent = Intent(ACTION_UPDATE).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, value.state.name)
            putExtra(EXTRA_PROGRESS, value.progress)
            putExtra(EXTRA_CURRENT, value.current)
            putExtra(EXTRA_TOTAL, value.total)
            putExtra(EXTRA_SUCCESS, value.success)
            putExtra(EXTRA_FAILED, value.failed)
            putExtra(EXTRA_STAGE, value.stage)
            putExtra(EXTRA_MESSAGE, value.message)
        }
        sendBroadcast(intent)
        if (value.state == ConversionState.RUNNING) {
            getSystemService(NotificationManager::class.java).notify(notificationId, notification(value))
        }
    }

    private fun notification(value: ConversionSnapshot): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("正在制作实况照片")
            .setContentText(value.stage.ifBlank { "正在准备…" })
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setOngoing(value.state == ConversionState.RUNNING)
            .setOnlyAlertOnce(true)
            .setProgress(100, value.progress, value.total == 0)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(channelId, "实况照片转换", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
