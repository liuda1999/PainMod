# PainMod Logo / Icon / Branding 待替换清单

> 本清单由 PainMod 二次开发初始化整理（2026-12-10）生成。**未替换、未删除、未重绘、未重命名任何图片文件**——仅登记待办。替换时请同步更新引用方并重跑编译验证。

## 一、应用内资源（随 APK 打包）

| 序号 | 资源路径 | 用途 | 引用位置 | 尺寸/格式 | 含旧品牌风险 | 替换注意事项 | 优先级 | 状态 |
|---|---|---|---|---|---|---|---|---|
| 1 | app/src/main/res/drawable-nodpi/mika_launcher_art.png | 自适应启动图标前景图 | mipmap-anydpi-v26/ic_launcher.xml L4 `@drawable/mika_launcher_art`；AndroidManifest.xml L169 `android:icon="@mipmap/ic_launcher"` | PNG 25.7KB（nodpi） | 已消除 | **已替换（c231f16/f1a15db）**：新 logo「生气纸箱机器人」覆盖同路径内容；启动图标 mipmap 全系列同步换新 | P0 | ✅ 已替换 |
| 2 | app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml | 自适应图标定义（背景纯黑+前景） | AndroidManifest.xml L169 android:icon | XML 256B | 低（引用链） | 替换前景图时本文件可不动；如改引用名需同步 manifest 校验 | P0 | 未替换 |
| 3 | app/src/main/res/drawable/ic_notification.xml | 通知栏小图标（胶囊/前台服务） | AndroidManifest.xml L316 android:icon="@drawable/ic_notification"；代码 NotifyChannel 构建 | Vector XML 754B | 中（矢量路径为旧标） | 矢量 path 数据替换；白色单色规范（notification 图标需 alpha mask）。注：本次整理仅更新了文件内**注释文字**（Mika 标志→PainMod 标志），矢量路径数据未动，渲染不变 | P1 | 矢量未替换（仅注释文字已更新） |
| 4 | app/src/main/java/com/wangzan101/mika/ui/components/Logo.kt | 应用内代码绘制的 Logo 组件（MikaLogo composable） | 设置页/关于页/对话页多处调用 `MikaLogo(...)` | Composable 代码 | 已消除 | **内容已随资源解决（2026-12-15 核验）**：`rememberMikaLogoPainter` 的 fallback 即 `R.drawable.mika_launcher_art`（已换新图），用户自定义 logo 机制不变；组件名 MikaLogo 属类名保留项，函数未改 | P1 | ✅ 内容已换新（fallback 资源已替换） |

## 二、文档媒体（docs，不进 APK）

| 序号 | 资源路径 | 用途 | 引用位置 | 尺寸/格式 | 含旧品牌风险 | 替换注意事项 | 优先级 | 状态 |
|---|---|---|---|---|---|---|---|---|
| 5 | docs/media/logo.png | README 顶部 Logo | README.md L3 / README.en.md L3 `<img src="docs/media/logo.png" alt="PainMod">` | 1024x1024 PNG 25.7KB | 已消除 | **已替换（2026-12-15）**：原为上游 Mika 旧图（自 fork 初始化未动过），已用本项目新 logo（mika_launcher_art.png 同图）覆盖；README 中英文版门面即本项目 logo | P1 | ✅ 已替换 |
| 6 | docs/media/readme/hero.webp | README 开场演示动画（含旧 Logo 开帧） | README.md 主图 | webp 动图 | 高 | 需重录演示（含新 UI/新 Logo）；暂保留不影响功能 | P2 | 未替换 |
| 7 | docs/media/star-banner-v2.png | Trendshift 徽章横幅 | README.md | 1240x280 PNG | 中 | 上游奖项横幅，含旧名文字；可移除或重绘 | P2 | 未替换 |
| 8 | docs/media/*.gif / *.jpg（amazon-cart、boss-greet、food-order、google-flights、hacker-news、music-vip、wechat-group、wechat-send-side、xhs-summary、conversation-usage、job-greet 等） | 功能演示截图/录屏（画面内含旧 App 界面与旧名） | README.md、docs/readme/* 多语言版 | 各异 | 中（画面内容） | 统一重录；属内容更新非资源改名 | P3 | 未替换 |

## 三、替换原则（本清单约定）
1. **图片文件名一律不改**（含 `mika_launcher_art.png` 文件名）：避免破坏引用链；新图覆盖同路径内容，或新建文件+同步改 XML 引用。
2. 引用链以 AndroidManifest android:icon/roundIcon、adaptive-icon XML、Compose painterResource 三处为准，替换后必须 `:app:assembleDebug` 回归。
3. 本清单不含任何签名/密钥信息。`mika_*` 工具名（mika_status 等）为**代码级内部标识**，见最终报告"高风险保留项"，不随 Logo 替换处理。

## 四、已完成说明
- 应用显示名 `app_name` 已为「痛苦模组」；devInstall 变体显示名已更新为 `PainMod Dev`。
- 文档/提示词/字符串文案中的显示名已统一（英文 PainMod、中文「痛苦模组」/繁体「痛苦模組」），见最终报告变更清单。
- **哈希核验（2026-12-10）**：55 项图片+图标定义 XML 与改名前基线逐字节对比，54 项完全一致；唯一差异为 ic_notification.xml 的注释文字（非渲染数据），**全部二进制图片未被修改**。
- 小应用来源角标字符串已同步：`miniapp_ui_by_mika` 资源 key 保留，简体值「痛苦模组记的」、繁体值「痛苦模組記的」，与 `skills/miniapp-authoring/SKILL.md` 文档一致。
