# 手势注入体验优化（待开工统一处理）

> 记录于 2026-12-08。来源:用户对「模拟点击/滑动」能力的三个追问,确认为后续打磨项。
> 本项目核心承诺:模拟用户点击与滑动拖动。当前能力已完整可用,以下为体验级优化,纳入正式开工统一处理。

## 现状(代码事实)

- 注入通道:`cap/phone/a11y/ScreenAccessibility.kt` L145-186
  - `gesture(displayId, path, durationMs)` —— 任意 Path 轨迹单指手势(点击=短笔、滑动/拖动=长笔)
  - `gesture(displayId, paths, durationMs)` —— 多笔并发
  - `taps(displayId, x, y, count, holdMs, gapMs)` —— 连点/长按(holdMs)
  - 底层 `dispatchGesture(GestureDescription)` + `setDisplayId`(Android 11+,支持虚拟屏)
  - 注入期间浮层自动触摸隔离(`passInjectedGesturesThrough`)
- 定位方式:无障碍树控件 bounds 中心点(语义定位,非盲坐标)
- 核对闭环:动作后截屏(`MainShot`)核对,失败重试/换路径

## 三条待优化项

### 1. 点击位置准确性
- 注入本身像素级精确;偶发偏差来自上游决策(模型选错控件)
- 优化:决策后先高亮目标控件(0.3s 预览再注入);bounds 中心点对超大控件改为「有效点击区」判定(按钮按内容区,列表按可视中心);连续失败的控件改用截屏+OCR 兜底定位

### 2. 拖动轨迹可控性
- Path 已支持任意曲线(lineTo/quadTo/cubicTo),时长精确;单笔为系统匀速插值
- 优化:封装「变速轨迹」——长拖动用分段 StrokeDescription(continueStroke)逼近人手起快停慢;常用轨迹预制(快速列表甩动带惯性长度的估算、滑块拖到精确值的两段式「快拖+微调」)

### 3. 反应速度
- 注入毫秒级;单步 1~3s 的延迟主要在 LLM 决策与截屏核对
- 优化:多步任务一次规划多步动作序列(摊薄推理延迟);无障碍树缓存的直接命中(同屏重复操作不重复走 LLM);核对截屏按需化(低风险动作免核对)

## 验收口径(开工时定稿)

- 常规 App(设置/浏览器/社交)单步点击一次到位率 ≥95%
- 滑块/列表拖动首试到位率 ≥90%
- 连续 10 步任务无人工干预完成率 ≥80%

## 关联

- 上层消费者:任务引擎(task/takeover)、语音对话派单(wake→阶段3 门控后接入)
- 可复用:CapsuleVoice 的按住交互、MainShot 截屏核对、AgentPip 实时画面
