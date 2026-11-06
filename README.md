# 视频实况工坊（OPPO 真机测试版）

这是一个完全离线运行的原生 Android MVP：从系统相册选择视频，用拖拽条指定每段约 1–5 秒，可选择一张统一封面，然后批量生成 OPPO O-Live Photo V2 并保存到 `Pictures/视频实况`。

首页包含两个独立模块：一个长视频平均切片，以及多个短视频批量转实况。批量模块一次最多选择 30 个视频，每个视频生成一张实况照片，超过 4 秒时只保留前 4 秒。

## 当前能力

- Android 10（API 29）及以上
- H.264、H.265、AV1 视频轨道
- AAC 音频；其他音频编码会被忽略
- 按目标时长平均切分，并把内部边界吸附到最近视频关键帧
- 自定义图片自动旋转、居中裁剪至视频画幅
- Android Motion Photo 1.0 XMP + OPPO `OpCamera` O-Live Photo V2 字段
- OPPO 相册识别所需的 EXIF `UserComment=oplus_10485792`
- 自定义封面可跳过；未选择时，每个片段使用自身第 0 秒第一帧作为封面
- 系统相册批量选择视频、素材确认、移除和继续添加
- 批量任务串行转换、逐项失败隔离；每条最长输出 4 秒
- 批量素材信息与缩略图使用双线程后台分析并缓存，避免主界面无响应
- 两个模块均提供一个“实况照片声音”开关，默认关闭；开启后保留 AAC 声音
- 前台转换通知、进度、取消、逐片段失败隔离
- MediaStore 原子写入系统相册

## 项目结构

```text
MotionSlice/
├── app/                         # Android 应用模块
│   └── src/
│       ├── main/
│       │   ├── java/com/hongw/motionphoto/
│       │   │   ├── ui/          # 页面与用户交互
│       │   │   ├── service/     # 前台转换任务与进度状态
│       │   │   ├── media/       # 视频读取、切片、封面和相册写入
│       │   │   ├── packaging/   # OPPO 实况照片文件封装
│       │   │   └── planning/    # 切片与批量转换规则
│       │   └── res/              # Android 资源
│       └── test/                 # 与源码包结构对应的单元测试
├── docs/                         # 架构与维护文档
├── tools/                        # 独立验证工具
├── build.gradle.kts              # 根工程构建配置
└── settings.gradle.kts           # Gradle 模块配置
```

各目录的职责和依赖方向见 [架构说明](docs/ARCHITECTURE.md)。

## 构建

使用 JDK 17 和 Android SDK 34：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

调试 APK 位于：

```text
app/build/outputs/apk/debug/app-debug-0.6.apk
```

## OPPO 真机首轮测试

1. 安装 APK，允许通知权限。
2. 先用 9–15 秒、1080p、H.264/AAC 的普通 MP4 测试。
3. 片段时长选择 3 秒，封面选择一张清晰 JPEG。
4. 转换完成后进入 OPPO 系统相册的“视频实况”目录。
5. 记录是否显示实况标识、长按是否播放、是否有声音、重启后是否仍识别。
6. 如果相册只显示静态 JPEG，把目标机型、ColorOS 版本以及一张该手机原生拍摄的实况照片原文件提供给开发者，用于补充 OPPO 厂商元数据。

可将手机生成文件拉到电脑后验证基本结构：

```bash
python3 tools/verify_motion_photo.py TEST_MP.jpg
```

## 已知限制

- 第一版采用无重编码关键帧切片，因此实际片段时长会围绕目标值小幅变化。
- 暂不转码不受支持的视频编码，也不把非 AAC 音频转成 AAC。
- OPPO 没有公开第三方实况照片写入 API；标准文件能否显示为实况照片，以目标机型真机结果为准。
- 选择自定义封面后，同一张封面会应用到所有片段。
