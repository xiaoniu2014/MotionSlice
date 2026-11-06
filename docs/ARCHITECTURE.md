# MotionSlice 架构说明

## 目录职责

| 目录 | 职责 |
| --- | --- |
| `ui` | 系统相册选择、参数设置、进度展示和完成页面 |
| `service` | 在前台服务中执行单视频或批量转换，并发布任务状态 |
| `media` | 读取媒体信息、无重编码切片、生成封面和写入系统相册 |
| `packaging` | 将 JPEG 与 MP4 封装为 OPPO 可识别的 Motion Photo |
| `planning` | 计算平均切片边界、批量视频数量和时长限制 |

测试代码放在 `app/src/test` 下，并使用与被测源码一致的包路径。

## 依赖方向

```text
ui ───────────────▶ service
│                     │
├────▶ media ◀────────┤
├────▶ planning ◀─────┤
│                     ├────▶ packaging
│                     └────▶ Android MediaStore
└────▶ Android system picker
```

- `ui` 负责收集参数，不直接执行耗时转换。
- `service` 负责串联完整转换流程。
- `media`、`packaging` 和 `planning` 保持职责单一，方便独立测试和替换。
- 新功能优先放入对应职责目录，避免再次堆积到 Activity 或 Service 中。
