package com.hongw.motionphoto.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.hongw.motionphoto.R
import com.hongw.motionphoto.media.ClipMuxer
import com.hongw.motionphoto.media.VideoInfo
import com.hongw.motionphoto.planning.BatchPlanner
import com.hongw.motionphoto.service.BatchConversionService
import com.hongw.motionphoto.service.ConversionService
import com.hongw.motionphoto.service.ConversionSnapshot
import com.hongw.motionphoto.service.ConversionState
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil

class MainActivity : Activity() {
    private data class BatchAnalysis(
        val info: VideoInfo? = null,
        val thumbnail: Bitmap? = null,
        val error: String? = null
    )

    private data class BatchRow(
        val image: ImageView,
        val detail: TextView
    )

    private lateinit var root: FrameLayout
    private var videoUri: Uri? = null
    private var coverUri: Uri? = null
    private var singleVideoInfo: VideoInfo? = null
    private var singleVideoThumbnail: Bitmap? = null
    private var singleAnalysisGeneration = 0
    private var targetSeconds = 3
    private var keepSingleAudio = false
    private var keepBatchAudio = false
    private val batchVideoUris = mutableListOf<Uri>()
    private val batchAnalysisCache = linkedMapOf<Uri, BatchAnalysis>()
    private val batchAnalysisInFlight = mutableSetOf<Pair<Int, Uri>>()
    private val batchRows = mutableMapOf<Uri, BatchRow>()
    private val mediaAnalysisExecutor = Executors.newFixedThreadPool(2)
    private var batchAnalysisGeneration = 0
    private var batchSummaryView: TextView? = null
    private var batchStartButton: Button? = null
    private var receiverRegistered = false

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val isBatch = intent?.action == BatchConversionService.ACTION_UPDATE
            if (intent?.action != ConversionService.ACTION_UPDATE && !isBatch) return
            val value = ConversionSnapshot(
                state = runCatching {
                    ConversionState.valueOf(intent.getStringExtra(ConversionService.EXTRA_STATE).orEmpty())
                }.getOrDefault(ConversionState.IDLE),
                progress = intent.getIntExtra(ConversionService.EXTRA_PROGRESS, 0),
                current = intent.getIntExtra(ConversionService.EXTRA_CURRENT, 0),
                total = intent.getIntExtra(ConversionService.EXTRA_TOTAL, 0),
                success = intent.getIntExtra(ConversionService.EXTRA_SUCCESS, 0),
                failed = intent.getIntExtra(ConversionService.EXTRA_FAILED, 0),
                stage = intent.getStringExtra(ConversionService.EXTRA_STAGE).orEmpty(),
                message = intent.getStringExtra(ConversionService.EXTRA_MESSAGE).orEmpty()
            )
            if (isBatch) {
                if (value.state == ConversionState.RUNNING) renderBatchProgress(value) else renderBatchComplete(value)
            } else {
                if (value.state == ConversionState.RUNNING) renderProgress(value) else renderComplete(value)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(247, 248, 252)) }
        setContentView(root)
        when {
            BatchConversionService.snapshot.state == ConversionState.RUNNING ->
                renderBatchProgress(BatchConversionService.snapshot)
            ConversionService.snapshot.state == ConversionState.RUNNING ->
                renderProgress(ConversionService.snapshot)
            BatchConversionService.snapshot.state in setOf(ConversionState.COMPLETED, ConversionState.FAILED, ConversionState.CANCELLED) ->
                renderBatchComplete(BatchConversionService.snapshot)
            ConversionService.snapshot.state in setOf(ConversionState.COMPLETED, ConversionState.FAILED, ConversionState.CANCELLED) ->
                renderComplete(ConversionService.snapshot)
            else -> renderHome()
        }
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter(ConversionService.ACTION_UPDATE).apply {
                addAction(BatchConversionService.ACTION_UPDATE)
            }
            registerReceiver(updateReceiver, filter, RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(updateReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    @Deprecated("Deprecated in Activity, retained for Android 10 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == PICK_BATCH_VIDEOS) {
            val selected = mutableListOf<Uri>()
            data?.clipData?.let { clips ->
                for (index in 0 until clips.itemCount) selected += clips.getItemAt(index).uri
            }
            data?.data?.let(selected::add)
            selected.distinct().forEach { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                if (uri !in batchVideoUris && batchVideoUris.size < BatchPlanner.MAX_ITEMS) batchVideoUris += uri
            }
            if (batchVideoUris.isEmpty()) showError("没有选择视频") else renderBatchConfirm()
            return
        }
        val uri = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        when (requestCode) {
            PICK_VIDEO -> {
                clearSingleAnalysis()
                keepSingleAudio = false
                videoUri = uri
                coverUri = null
                runCatching { renderSettings() }
                    .onFailure { showError(it.message ?: "无法读取这个视频") }
            }
            PICK_COVER -> {
                coverUri = uri
                renderCover()
            }
        }
    }

    private fun renderHome() {
        page {
            addView(stepLabel("视频实况工坊 · OPPO"))
            addView(title("选择你要使用的功能"))
            addView(body("所有视频处理均在手机本地完成，生成结果保存到系统相册。"))
            addSpace(24)
            addView(card().apply {
                addView(emoji("▶"))
                addView(subtitle("视频平均切片"))
                addView(caption("选择一个长视频，平均切成 1–5 秒片段并生成多张实况照片"))
                addSpace(18)
                addView(primaryButton("进入视频切片") { pickDocument("video/*", PICK_VIDEO) })
            })
            addSpace(16)
            addView(card().apply {
                addView(emoji("▦"))
                addView(subtitle("批量视频转实况"))
                addView(caption("从相册批量选择视频，每个视频生成一张实况照片；最长保留前 4 秒"))
                addSpace(18)
                addView(primaryButton("批量选择视频") {
                    clearBatchSelection()
                    keepBatchAudio = false
                    pickMultipleVideos()
                })
            })
            addSpace(18)
            addView(caption("输出将保存到：相册 / 视频实况\n生成结果采用 Android Motion Photo 格式，并附带 OPPO 兼容字段。"))
        }
    }

    private fun renderSettings() {
        val uri = videoUri ?: return renderHome()
        val cachedInfo = singleVideoInfo
        if (cachedInfo != null) {
            renderSettingsReady(cachedInfo, singleVideoThumbnail)
            return
        }
        val generation = ++singleAnalysisGeneration
        page {
            addView(backHeader("片段设置") { renderHome() })
            gravity = Gravity.CENTER_HORIZONTAL
            addSpace(48)
            addView(ProgressBar(this@MainActivity))
            addSpace(16)
            addView(subtitle("正在后台读取视频…"))
            addView(caption("页面保持可响应，请稍候"))
        }
        mediaAnalysisExecutor.execute {
            val result = runCatching { ClipMuxer.readVideoInfo(this, uri) }
            val thumbnail = if (result.isSuccess) loadVideoThumbnail(uri, 720) else null
            runOnUiThread {
                if (generation != singleAnalysisGeneration || uri != videoUri) {
                    thumbnail?.recycle()
                    return@runOnUiThread
                }
                result.onSuccess { info ->
                    singleVideoInfo = info
                    singleVideoThumbnail = thumbnail
                    renderSettingsReady(info, thumbnail)
                }.onFailure {
                    thumbnail?.recycle()
                    showError(it.message ?: "无法读取这个视频")
                    renderHome()
                }
            }
        }
    }

    private fun renderSettingsReady(info: VideoInfo, thumbnail: Bitmap?) {
        page {
            addView(backHeader("片段设置") { renderHome() })
            addView(ImageView(this@MainActivity).apply {
                layoutParams = fullWidth(dp(220))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.rgb(225, 229, 239))
                if (thumbnail != null) setImageBitmap(thumbnail) else setImageResource(android.R.drawable.ic_media_play)
            })
            addSpace(14)
            addView(card().apply {
                addView(subtitle("已选择视频"))
                val rotated = info.rotation == 90 || info.rotation == 270
                val width = if (rotated) info.height else info.width
                val height = if (rotated) info.width else info.height
                addView(caption("${formatDuration(info.durationUs)}  ·  ${width} × ${height}"))
            })
            addSpace(20)
            addView(subtitle("每段大约多少秒？"))
            addView(body("我们会平均分配片段，并将边界调整到最近关键帧。"))
            addSpace(12)
            val secondsValue = subtitle("每段约 $targetSeconds 秒").apply {
                gravity = Gravity.CENTER
            }
            addView(secondsValue)
            val secondsSlider = SeekBar(this@MainActivity).apply {
                max = 4
                progress = targetSeconds - 1
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            addView(secondsSlider, fullWidth())
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                (1..5).forEach { second ->
                    addView(caption("$second 秒").apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
            }, fullWidth())
            addSpace(6)
            val estimate = TextView(this@MainActivity).apply {
                text = "当前约生成 ${ceil(info.durationUs / 1_000_000.0 / targetSeconds).toInt()} 张"
                textSize = 13f
                setTextColor(Color.DKGRAY)
                gravity = Gravity.CENTER
            }
            addView(estimate)
            secondsSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val seconds = progress + 1
                    targetSeconds = seconds
                    secondsValue.text = "每段约 $seconds 秒"
                    estimate.text = "当前约生成 ${ceil(info.durationUs / 1_000_000.0 / seconds).toInt()} 张"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
            addSpace(22)
            addView(subtitle("实况照片声音"))
            addView(body("默认关闭。开启后会保留原视频中的 AAC 音轨。"))
            addSpace(10)
            addView(soundSwitch(keepSingleAudio) { keepSingleAudio = it })
            addSpace(28)
            addView(primaryButton("下一步：选择封面") {
                renderCover()
            })
        }
    }

    private fun renderCover() {
        if (videoUri == null) return renderHome()
        page {
            addView(backHeader("选择封面") { renderSettings() })
            addView(body("封面为可选项。不选择时，会自动使用每个视频片段自身的画面作为封面。"))
            addSpace(20)
            val selected = coverUri
            if (selected == null) {
                addView(card().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(emoji("＋"))
                    addView(subtitle("使用片段默认封面"))
                    addView(caption("你可以直接开始转换，也可以从相册选择一张统一封面。"))
                    addSpace(14)
                    addView(secondaryButton("从相册选择图片") { pickDocument("image/*", PICK_COVER) })
                })
            } else {
                addView(preview(selected, isVideo = false))
                addSpace(12)
                addView(secondaryButton("重新选择封面") { pickDocument("image/*", PICK_COVER) })
            }
            addSpace(24)
            addView(primaryButton(if (selected == null) "不选封面，直接转换" else "开始转换") {
                startConversion()
            })
        }
    }

    private fun startConversion() {
        val video = videoUri ?: return
        val cover = coverUri
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 900)
        }
        val intent = Intent(this, ConversionService::class.java).apply {
            action = ConversionService.ACTION_START
            putExtra(ConversionService.EXTRA_VIDEO_URI, video.toString())
            if (cover != null) putExtra(ConversionService.EXTRA_COVER_URI, cover.toString())
            putExtra(ConversionService.EXTRA_SECONDS, targetSeconds)
            putExtra(ConversionService.EXTRA_KEEP_AUDIO, keepSingleAudio)
        }
        startForegroundService(intent)
        renderProgress(ConversionSnapshot(state = ConversionState.RUNNING, stage = "正在准备…"))
    }

    private fun renderProgress(value: ConversionSnapshot) {
        page {
            gravity = Gravity.CENTER_HORIZONTAL
            addSpace(42)
            addView(emoji("◉"))
            addView(title("正在制作实况照片"))
            addView(body("请保持手机电量充足。你可以暂时离开 App，转换会继续运行。"))
            addSpace(34)
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = value.progress
            }, fullWidth(dp(18)))
            addSpace(12)
            addView(subtitle("${value.progress}%"))
            addView(caption(value.stage.ifBlank { "正在准备…" }))
            if (value.total > 0) addView(caption("成功 ${value.success} · 失败 ${value.failed}"))
            addView(caption("声音：${if (keepSingleAudio) "保留" else "关闭"}"))
            addSpace(36)
            addView(secondaryButton("取消转换") {
                startService(Intent(this@MainActivity, ConversionService::class.java).apply {
                    action = ConversionService.ACTION_CANCEL
                })
            })
        }
    }

    private fun renderComplete(value: ConversionSnapshot) {
        val success = value.state == ConversionState.COMPLETED
        page {
            gravity = Gravity.CENTER_HORIZONTAL
            addSpace(36)
            addView(emoji(if (success) "✓" else "!"))
            addView(title(if (success) "转换完成" else if (value.state == ConversionState.CANCELLED) "已取消" else "转换没有完成"))
            addView(body(value.message.ifBlank { if (success) "实况照片已经保存到系统相册。" else "请更换视频后重试。" }))
            if (value.total > 0) {
                addSpace(18)
                addView(card().apply {
                    addView(subtitle("处理结果"))
                    addView(body("成功 ${value.success} 张    失败 ${value.failed} 张"))
                    addView(caption("保存位置：Pictures / 视频实况"))
                })
            }
            addSpace(28)
            if (success) addView(primaryButton("打开相册") { openGallery() })
            addSpace(10)
            addView(secondaryButton("再转换一个视频") {
                clearSingleAnalysis()
                keepSingleAudio = false
                videoUri = null
                coverUri = null
                renderHome()
            })
        }
    }

    private fun renderBatchConfirm() {
        val generation = batchAnalysisGeneration
        batchRows.clear()
        page {
            addView(backHeader("确认批量视频") {
                clearBatchSelection()
                renderHome()
            })
            addView(title("已选择 ${batchVideoUris.size} 个视频"))
            addView(body("每个视频生成一张实况照片；超过 4 秒的视频只保留前 4 秒。"))
            addSpace(12)
            addView(card().apply {
                addView(subtitle("转换预览"))
                val summary = caption("正在后台分析 ${batchVideoUris.size} 个视频…")
                batchSummaryView = summary
                addView(summary)
            })
            addSpace(14)
            addView(card().apply {
                addView(subtitle("实况照片声音"))
                addView(caption("默认关闭，统一应用到本次选择的全部视频"))
                addSpace(8)
                addView(soundSwitch(keepBatchAudio) { keepBatchAudio = it })
            })
            addSpace(16)
            batchVideoUris.forEachIndexed { index, uri ->
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = getDrawable(R.drawable.bg_card)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    val image = ImageView(this@MainActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(Color.rgb(225, 229, 239))
                        setImageResource(android.R.drawable.ic_media_play)
                    }
                    addView(image, LinearLayout.LayoutParams(dp(76), dp(76)))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), 0, dp(8), 0)
                        addView(subtitle("视频 ${index + 1}"))
                        val detail = caption("正在分析视频信息…")
                        addView(detail)
                        batchRows[uri] = BatchRow(image, detail)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(Button(this@MainActivity).apply {
                        text = "移除"
                        isAllCaps = false
                        setTextColor(Color.rgb(190, 50, 50))
                        setBackgroundColor(Color.TRANSPARENT)
                        setOnClickListener {
                            batchVideoUris.remove(uri)
                            batchAnalysisCache.remove(uri)?.thumbnail?.recycle()
                            if (batchVideoUris.isEmpty()) {
                                clearBatchSelection()
                                renderHome()
                            } else renderBatchConfirm()
                        }
                    }, LinearLayout.LayoutParams(dp(64), dp(52)))
                }, fullWidth())
                bindBatchRow(uri)
                addSpace(10)
            }
            if (batchVideoUris.size < BatchPlanner.MAX_ITEMS) {
                addView(secondaryButton("继续添加视频") { pickMultipleVideos() })
                addSpace(10)
            }
            val startButton = primaryButton("正在分析素材…") {
                val valid = batchVideoUris.filter { batchAnalysisCache[it]?.info != null }
                if (valid.isEmpty()) showError("没有可以转换的视频") else startBatchConversion(valid)
            }.apply {
                isEnabled = false
                alpha = .45f
            }
            batchStartButton = startButton
            addView(startButton)
        }
        updateBatchSummary()
        analyzeBatchVideos(generation)
    }

    private fun analyzeBatchVideos(generation: Int) {
        batchVideoUris.filter { uri ->
            uri !in batchAnalysisCache && batchAnalysisInFlight.add(generation to uri)
        }.forEach { uri ->
            mediaAnalysisExecutor.execute {
                val infoResult = runCatching { ClipMuxer.readVideoInfo(this, uri) }
                val analysis = if (infoResult.isSuccess) {
                    BatchAnalysis(
                        info = infoResult.getOrNull(),
                        thumbnail = loadVideoThumbnail(uri, 240)
                    )
                } else {
                    BatchAnalysis(error = infoResult.exceptionOrNull()?.message ?: "无法读取视频")
                }
                runOnUiThread {
                    batchAnalysisInFlight.remove(generation to uri)
                    if (generation != batchAnalysisGeneration || uri !in batchVideoUris) {
                        analysis.thumbnail?.recycle()
                        return@runOnUiThread
                    }
                    batchAnalysisCache[uri] = analysis
                    bindBatchRow(uri)
                    updateBatchSummary()
                }
            }
        }
    }

    private fun bindBatchRow(uri: Uri) {
        val row = batchRows[uri] ?: return
        val analysis = batchAnalysisCache[uri]
        when {
            analysis == null -> {
                row.detail.text = "正在后台分析…"
                row.detail.setTextColor(Color.rgb(110, 117, 134))
            }
            analysis.info == null -> {
                row.detail.text = analysis.error ?: "无法读取，将不会转换"
                row.detail.setTextColor(Color.rgb(190, 50, 50))
            }
            analysis.info.durationUs > BatchPlanner.MAX_DURATION_US -> {
                row.detail.text = "原始 ${formatDuration(analysis.info.durationUs)}  ·  输出前 4.0 秒"
                row.detail.setTextColor(Color.rgb(210, 115, 15))
                analysis.thumbnail?.let(row.image::setImageBitmap)
            }
            else -> {
                row.detail.text = "完整保留 ${formatDuration(analysis.info.durationUs)}"
                row.detail.setTextColor(Color.rgb(110, 117, 134))
                analysis.thumbnail?.let(row.image::setImageBitmap)
            }
        }
    }

    private fun updateBatchSummary() {
        val analyses = batchVideoUris.mapNotNull(batchAnalysisCache::get)
        val pending = batchVideoUris.size - analyses.size
        val invalid = analyses.count { it.info == null }
        val trim = analyses.count { (it.info?.durationUs ?: 0) > BatchPlanner.MAX_DURATION_US }
        val valid = analyses.size - invalid
        val complete = valid - trim
        batchSummaryView?.text = if (pending > 0) {
            "已分析 ${analyses.size}/${batchVideoUris.size}  ·  后台处理中 $pending 个"
        } else {
            "完整保留 $complete 个  ·  截取前 4 秒 $trim 个  ·  无法读取 $invalid 个"
        }
        batchStartButton?.apply {
            text = if (pending > 0) "正在分析素材…" else "开始转换 $valid 个视频"
            isEnabled = pending == 0 && valid > 0
            alpha = if (isEnabled) 1f else .45f
        }
    }

    private fun startBatchConversion(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 901)
        }
        startForegroundService(Intent(this, BatchConversionService::class.java).apply {
            action = BatchConversionService.ACTION_START
            putStringArrayListExtra(BatchConversionService.EXTRA_VIDEO_URIS, ArrayList(uris.map(Uri::toString)))
            putExtra(BatchConversionService.EXTRA_KEEP_AUDIO, keepBatchAudio)
        })
        renderBatchProgress(
            ConversionSnapshot(state = ConversionState.RUNNING, total = uris.size, stage = "正在准备批量转换…")
        )
    }

    private fun renderBatchProgress(value: ConversionSnapshot) {
        page {
            gravity = Gravity.CENTER_HORIZONTAL
            addSpace(36)
            addView(emoji("▦"))
            addView(title("正在批量转换"))
            addView(body("视频会逐个处理。你可以暂时离开 App，转换将在后台继续。"))
            addSpace(30)
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = value.progress
            }, fullWidth(dp(18)))
            addSpace(12)
            addView(subtitle("${value.progress}%"))
            addView(caption(value.stage.ifBlank { "正在准备…" }))
            addView(caption("成功 ${value.success}  ·  失败 ${value.failed}  ·  共 ${value.total} 个"))
            addView(caption("声音：${if (keepBatchAudio) "保留" else "关闭"}"))
            addSpace(32)
            addView(secondaryButton("取消剩余任务") {
                startService(Intent(this@MainActivity, BatchConversionService::class.java).apply {
                    action = BatchConversionService.ACTION_CANCEL
                })
            })
        }
    }

    private fun renderBatchComplete(value: ConversionSnapshot) {
        val success = value.state == ConversionState.COMPLETED
        page {
            gravity = Gravity.CENTER_HORIZONTAL
            addSpace(36)
            addView(emoji(if (success) "✓" else "!"))
            addView(title(if (success) "批量转换完成" else if (value.state == ConversionState.CANCELLED) "已取消" else "批量转换失败"))
            addView(body(value.message.ifBlank { "批量任务已经结束。" }))
            addSpace(18)
            addView(card().apply {
                addView(subtitle("处理结果"))
                addView(body("成功 ${value.success} 张    失败 ${value.failed} 张"))
                addView(caption("保存位置：Pictures / 视频实况"))
            })
            addSpace(26)
            if (value.success > 0) addView(primaryButton("打开相册") { openGallery() })
            addSpace(10)
            addView(secondaryButton("再选择一批视频") {
                clearBatchSelection()
                keepBatchAudio = false
                pickMultipleVideos()
            })
            addSpace(10)
            addView(secondaryButton("返回首页") { renderHome() })
        }
    }

    private fun page(content: LinearLayout.() -> Unit) {
        root.removeAllViews()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(32))
            content()
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun preview(uri: Uri, isVideo: Boolean): ImageView = ImageView(this).apply {
        layoutParams = fullWidth(dp(220))
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(Color.rgb(225, 229, 239))
        clipToOutline = true
        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(this@MainActivity, uri)
                val frame: Bitmap? = retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
                setImageBitmap(frame)
            }
            retriever.release()
        } else setImageURI(uri)
    }

    private fun loadVideoThumbnail(uri: Uri, size: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this@MainActivity, uri)
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
        } catch (_: Throwable) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun clearBatchSelection() {
        batchAnalysisGeneration++
        batchAnalysisCache.values.forEach { analysis ->
            analysis.thumbnail?.takeIf { !it.isRecycled }?.recycle()
        }
        batchAnalysisCache.clear()
        batchAnalysisInFlight.clear()
        batchVideoUris.clear()
        batchRows.clear()
        batchSummaryView = null
        batchStartButton = null
    }

    private fun clearSingleAnalysis() {
        singleAnalysisGeneration++
        singleVideoThumbnail?.takeIf { !it.isRecycled }?.recycle()
        singleVideoThumbnail = null
        singleVideoInfo = null
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.bg_card)
        setPadding(dp(18), dp(18), dp(18), dp(18))
        layoutParams = fullWidth()
    }

    private fun backHeader(text: String, action: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(Button(this@MainActivity).apply {
            this.text = "‹"
            textSize = 27f
            setTextColor(Color.rgb(47, 107, 255))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        addView(subtitle(text), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(22, 27, 42))
        setPadding(0, dp(8), 0, dp(10))
    }

    private fun subtitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(25, 30, 44))
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.rgb(80, 87, 106))
        setLineSpacing(0f, 1.3f)
    }

    private fun caption(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.rgb(110, 117, 134))
        setLineSpacing(0f, 1.25f)
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun stepLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(47, 107, 255))
        letterSpacing = .08f
    }

    private fun emoji(text: String) = TextView(this).apply {
        this.text = text
        textSize = 42f
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(47, 107, 255))
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun primaryButton(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = getDrawable(R.drawable.bg_primary_button)
        setOnClickListener { action() }
        layoutParams = fullWidth(dp(56))
    }

    private fun secondaryButton(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(47, 107, 255))
        isAllCaps = false
        background = getDrawable(R.drawable.bg_secondary_button)
        setOnClickListener { action() }
        layoutParams = fullWidth(dp(56))
    }

    @Suppress("DEPRECATION")
    private fun soundSwitch(initialValue: Boolean, onChanged: (Boolean) -> Unit) = Switch(this).apply {
        text = "保留视频声音"
        textSize = 15f
        setTextColor(Color.rgb(38, 43, 55))
        isChecked = initialValue
        setPadding(dp(4), 0, dp(4), 0)
        setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        layoutParams = fullWidth(dp(48))
    }

    private fun LinearLayout.addSpace(height: Int) = addView(View(this@MainActivity), LinearLayout.LayoutParams(1, dp(height)))
    private fun fullWidth(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun pickDocument(type: String, requestCode: Int) {
        val collection = if (type.startsWith("video/")) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val galleryIntent = Intent(Intent.ACTION_PICK).apply {
            setDataAndType(collection, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(galleryIntent, requestCode)
        } catch (_: ActivityNotFoundException) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                this.type = type
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, requestCode)
        }
    }

    private fun pickMultipleVideos() {
        val pickerIntent = if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "video/*"
                putExtra(
                    MediaStore.EXTRA_PICK_IMAGES_MAX,
                    BatchPlanner.MAX_ITEMS.coerceAtMost(MediaStore.getPickImagesMaxLimit())
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
        }
        try {
            startActivityForResult(pickerIntent, PICK_BATCH_VIDEOS)
        } catch (_: ActivityNotFoundException) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, PICK_BATCH_VIDEOS)
        }
    }

    private fun openGallery() {
        val intent = Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        runCatching { startActivity(intent) }.onFailure { showError("请从系统桌面打开相册") }
    }

    private fun showError(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun formatDuration(durationUs: Long): String {
        val seconds = durationUs / 1_000_000.0
        return if (seconds < 60) String.format(Locale.CHINA, "%.1f 秒", seconds)
        else String.format(Locale.CHINA, "%d 分 %02d 秒", seconds.toInt() / 60, seconds.toInt() % 60)
    }

    override fun onDestroy() {
        batchAnalysisGeneration++
        singleAnalysisGeneration++
        mediaAnalysisExecutor.shutdownNow()
        singleVideoThumbnail?.takeIf { !it.isRecycled }?.recycle()
        singleVideoThumbnail = null
        batchAnalysisCache.values.forEach { it.thumbnail?.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
        batchAnalysisCache.clear()
        super.onDestroy()
    }

    companion object {
        private const val PICK_VIDEO = 101
        private const val PICK_COVER = 102
        private const val PICK_BATCH_VIDEOS = 103
    }
}
