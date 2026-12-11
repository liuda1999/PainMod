# 整改台账（2026-12-11）

按提交顺序记录 2026-12-10 ~ 12-11 的一轮集中整改：每项标注对应提交、验证方式与遗留。状态 = ✅ 已完成 / 🔶 待验证 / ⬜ 未完成。

## 1. PainMod 全面改名与渠道摘除（✅ f5474cd + 0704fd6 + 3e20a73 部分）

- 包名、资源、CI、原型、文档散文名全部改为 PainMod；交付物见根目录 [PAINMOD_CHANGE_MANIFEST.md](../../PAINMOD_CHANGE_MANIFEST.md) 与 [PAINMOD_RETAINED_IDENTIFIERS.md](../../PAINMOD_RETAINED_IDENTIFIERS.md)。
- 关于页更新渠道摘除：MikaLinks 8 个 URL 常量置空占位（注释「后续填本项目 GitHub 地址」）、检查更新/自动更新/镜像入口与启动自动检查全部停用；语音包下载目录（DownloadUrls）不在摘除范围。
- 🔶 **遗留**：README 徽章与 `docs/install-with-agent*.md` 仍指向旧仓库 `github.com/wangzan101/Mika`（等本项目仓库地址确定后统一换）；⬜ 发版方式待确认（[release.md](release.md) 仍描述 GitHub 发布流程）。

## 2. 对话列表空对话治理（✅ 7b6417c）

- 根因：语音唤醒任务收尾轮 userText=""（DeskNotifier）+ 唤醒对话不记用户原话 → 列表大量空卡片。
- 修复：`firstDisplayText()` 兜底 + 收尾轮带任务名 + 仅系统轮对话折叠「系统记录」分组 + 编辑守卫。
- 验证：ChatListGovernanceTest 11 项；真机侧栏「系统记录」分组可见。

## 3. 归档索引上线与任务链路（✅ e3b6f4d）

- `ArchiveIndex` 双索引（按任务链 / 按时间天周月季年桶）接线到 store 的 append/truncate/delete，索引缺失自动全量重建；侧栏「任务链」分组（真机实测 20 条链）。
- 修复 `indexTurn` fromMs 不收拢导致的顺序相关漏桶（flake 真因）。
- 短对话死信（单轮无回复无产出）1 天快速归档 `runShortDead`；挂起派单持久化 `wake/pending_dispatch.json`（进程被杀后说「继续」仍接续，原话回填 DeskWords 核对源）。
- 🔶 **遗留**：挂起持久化的真机端到端（锁屏派任务→杀进程→重启→继续）**待验证**。

## 4. 启动崩溃修复（✅ d89bc68）

- 根因：Service 构造期（attachBaseContext 之前）调用 `context.filesDir` → NPE，WakeService 随启动创建导致整个应用无法启动。
- 修复：pendingFile 改 `by lazy` + `ensurePendingLoaded()` 三触点延迟读回。
- 验证：crash 缓冲区空、进程存活；真机确认。

## 5. 设置页五类信息架构重构（✅ 3e20a73）

- 首页五个一级入口：**模型 / 行动 / 技能 / 人格 / 高级**（映射表见设置重构 spec 附录 A，27 条目零丢失）。
- 模型类目页 + 模型详情页（ModelDetailScreen：该模型被哪些功能引用的影响关系视图）；**AI 接打电话的模型与功能归入模型类**（CallMode/CallThink/RealtimeVoice/通话设置）。
- 行动/技能/人格/高级类目页按映射迁移；SettingsPage 枚举与 parent()/depth() 按 37 值穷尽重写；设置搜索路径全部更新；13 语言路径提示文案 87 处同步（SettingsPathTextsTest 守护）。

## 6. v0.0.1 初始版 + 胶囊悬浮窗移除 + 金属设计体系（✅ facf7a2）

- 版本：`versionCode = 1`、`versionName = "0.0.1"`（BuildConfig/关于页自动派生）。
- **胶囊悬浮窗彻底移除**：capsule 包 43 文件、30 个专属测试、39 个字符串资源（×13）、manifest 磁贴组件、FeatureFlags 全部 capsule key、设置入口与搜索条目；被浏览器页内问答/助手面板语音/小应用钉选共用的逻辑抽为中性 `card/` 包（CardRun/CardThread/CardViews/HoldTalk/HandOff），功能等价保留。
- **保留**：语音唤醒浮层（WakeOverlay，SYSTEM_ALERT_WINDOW 因它保留）、画中画 AgentPip 与 pipOperate。
- **金属设计体系**：卡片四件套令牌（垂直渐变/1dp 亮棱描边/顶部高光亮线/柔和投影，深浅色双套）+ MikaType 十档字号字重重标定；27 处卡片容器自动继承；正文对比度 13.3:1（WCAG AA 以上）。
- 验证：main/unit/androidTest 编译全绿；真机冒烟（设置五类、无胶囊入口、关于行 0.0.1、侧栏任务链 20/系统记录/已归档 10）。

## 7. 回归基线说明（非本次引入）

- `:app:testDebugUnitTest` 在 Windows 机器上有 **111 个环境性既有失败**（ProcLaunch/RootfsInstaller/沙箱/语音包等 POSIX 依赖测试，A/B stash 实验证明与本轮改动无关）；CI（Linux）上应绿。
- `DecisionSettingsTest×2 / FeatureFlagsCapsuleTest×4(已随胶囊移除删除) / KeyPoolSingleKeyTest×1` 等属该基线。

## 8. 遗留与待确认清单

| # | 项 | 状态 | 说明 |
|---|---|---|---|
| L1 | README 徽章 / install-with-agent 文档指向旧仓库 | ⬜ 待办 | 等本项目 GitHub 地址 |
| L2 | 发版流程（release.md 描述 GitHub 发布，渠道已摘除） | ⚠️ 待确认 | 发版走什么渠道需产品决策 |
| L3 | openspec/ 内 capsule 相关 change（fix-323-capsule-open-stall 等） | ⚠️ 待确认 | 功能已移除，历史记录是否保留/归档需确认 |
| L4 | [capsule-controls.md](capsule-controls.md) 与 [assistant.md](assistant.md) 的胶囊表述 | ⬜ 待办 | 文档改写（索引已标注移除） |
| L5 | architecture.md 的胶囊章节正文改写 | ⬜ 待办 | 本次已加模块总览图与移除标注，正文逐节改写待办 |
| L6 | DownloadUrlsTest 白名单缺 hf-mirror.com | ⬜ 已知债务 | 语音包目录上游地址 |
| L7 | values-ja 等多语言翻译补齐 | ⬜ 已知债务 | 非本次引入 |
| L8 | 旧设置组标签字符串（settings_capabilities/preferences/data）无引用 | ⬜ 待清理 | Task 9 报告登记 |
| L9 | 挂起派单持久化真机端到端 | 🔶 待验证 | 见 §3 |
| L10 | 模型详情页（UseAsSheet → 功能与影响）真机深查 | 🔶 待验证 | 入口较深，需真机操作流 |
| L11 | iOS 审美深层页逐页复核 | 🔶 待验证 | Large Title 已覆盖首页/五类页/三个代表子页，其余 PageScaffold 页一行开关可加 |
| L12 | 语音唤醒 / 画中画 在新结构下的回归 | 🔶 待验证 | 胶囊移除后其共享代码改经 card 包，需真机过一遍语音会话与小窗任务 |
