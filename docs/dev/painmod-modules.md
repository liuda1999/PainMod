# PainMod 模块地图：功能、模块、依赖与拓扑（2026-12-16）

> 本文面向快速理解与重新设计：功能清单、模块职责、入口与调用链、接口与数据结构、外部集成、
> 项目拓扑图、文档一致性核对结果，以及计划大改的影响范围与风险。
> 逐类/逐文件的深入设计见 [architecture.md](architecture.md)（按代码现状、带类名与路径，24 节）。
> 基线：`v0.0.4`（versionCode 4，提交 `e416887`，CI 49560438173 全绿）。

## 1. 项目概览

| 项 | 内容 |
|---|---|
| 产品定位 | 住在你手机里的 AI 智能体：后台独立虚拟屏操作任意 App、打电话、浏览网页、跑代码、读写手机数据 |
| applicationId | `com.tongkumozu.app`（namespace `com.wangzan101.mika`） |
| 平台要求 | minSdk 29 / targetSdk 35 / compileSdk 36；沙箱仅 arm64；操作 App 建议 Android 14+ |
| Gradle 模块 | `:core`（纯 Kotlin 领域层 + JVM 单测）、`:app`（Android 应用） |
| 附属组件 | `companions/relay/`（Go 单主人单设备网关 + 只读 Web 控制台）、`tools/`（Python 资产工具链）、`eval/`（真机评测） |
| 语言/UI | Kotlin 2.1 + Compose（BOM 2024.12）；13 语言界面（`tools/i18n` 同步） |
| 隐私原则 | 无自建服务器：对话/任务/记忆只存本机（加密），模型调用直连用户自配服务商 |

## 2. 功能清单（按域）

| 域 | 功能 | 主要入口 | 关键代码 |
|---|---|---|---|
| 对话 | 多会话聊天、分支/归档/项目/搜索、草稿、插话 | 对话页（Route.Chat） | `chat/**`、`core/src/main/kotlin/com/wangzan101/mika/core/frontdesk/` |
| 首页 | 空对话仪表盘：设备/性能/今日用量/待处理/定时任务 | 空对话态 | `chat/ui/HomeDashboard.kt`、`ChatEmptyState.kt` |
| 个人助手 | 长期个人主会话、独立委派、结果回流 | Route.Personal（`personal_start` 开关） | `personal/**`、`core/src/main/kotlin/com/wangzan101/mika/core/personal/` |
| 免提唤醒 | 唤醒词 KWS→浮层对话→TTS 播报；三态浮层（灰加载/红错误/蓝紫正常）；本机 SenseVoice 优先 | WakeService 通知/开机自启 | `wake/**`、`voice/**`、`voice/ondevice` |
| 任务执行 | 后台虚拟屏操作任意 App；多任务并行/排队/手机座位；接管/插话/停止/回锁 | TaskService（specialUse FGS） | `task/**`、`cap/phone/**`、`core/src/main/kotlin/com/wangzan101/mika/core/agent/` |
| 定时任务 | 闹钟调度、条件比较、提醒、执行记录、免打扰 | 计划页 / TriggerAlarmReceiver | `task/TriggerRuntime.kt`、`core/src/main/kotlin/com/wangzan101/mika/core/trigger/` |
| 锁屏执行 | 熄屏/锁屏时无人值守唤醒+解锁+回锁（本机/远程开关+凭据） | 计划页「熄屏时运行」 | `device/**`、`core/src/main/kotlin/com/wangzan101/mika/core/device/`、`task/TaskGate.kt` |
| AI 电话 | 来电代接、代拨（标准 STT→LLM→TTS / Realtime）、纪要+微信跟进草稿 | 侧栏 AI 电话 | `calls/**`、`voicecall/**` |
| 内置浏览器 | 后台桌面级 WebView、登录态、下载上传、风控识别 | Route.Browser / 任务内 | `browser/**`、`cap/web` |
| Linux 沙箱 | 每会话 proot rootfs（Python/Node/shell）、终端、联网代理 | 任务工具 / TerminalActivity | `sandbox/**`、`cap/sandbox`、`core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/` |
| 手机数据 | 短信/通话/联系人/日历/健康/通知/剪贴板/位置/设置/App 管理 | 任务工具 `phone_*` | `cap/phonedata/**`、`core/src/main/kotlin/com/wangzan101/mika/core/cap/phone/` |
| 小应用 | 对话生成的小工具：独立界面+数据+数据来源（定时/网页/通知） | 设置›技能›小应用 | `miniapp/**`、`core/.../miniapp/` |
| 流程/清单 | 多步骤流程（2–8 步）、已存清单、常用任务 | 设置›技能 | `workflow/**`、`chat/SavedChecklists.kt` |
| 技能/知识 | 内置 App/Site 知识与 How-to 技能、用户技能、经验回放 | 提示词装配时注入 | `core/src/main/resources/{knowledge,skills}`、`core/src/main/kotlin/com/wangzan101/mika/core/learn/` |
| 记忆 | 事实/偏好记忆（加密）、会话内学习 | 设置›人格›记忆 | `memory/**`、`core/src/main/kotlin/com/wangzan101/mika/core/learn/` |
| 人格 | 可命名自定义指令、称呼、语音形象 | 设置›人格 | `settings/PersonaStore.kt`、`frontdesk` |
| MCP/电脑接入 | USB(adb)/Wi-Fi/远程 relay 三通道；手机作为 MCP server 暴露 `mika_*`；也可作 client 调外部 MCP | 设置›技能›连接电脑 | `mcp/**`、`core/src/main/kotlin/com/wangzan101/mika/core/mcp/`、`companions/relay/` |
| 消息渠道 | 微信/Telegram/Discord/Slack 收发任务；飞书配套（companions/mika-feishu） | 渠道保活 FGS | `wechat/telegram/discord/slack/**`、`channel/**` |
| 更新 | 启动/Wi-Fi 自动检查 GitHub Releases、下载校验、签名匹配后安装 | 设置›关于 | `about/**`（ApkUpdater/UpdateChecker） |
| 备份 | 口令加密全量导出/导入（恢复后盖层锁界面） | 设置›人格›备份 | `backup/**` |
| 暂停/退出 | 暂停一切活动；完全退出（可保留定时任务并自恢复） | 设置首页/计划页 | `settings/MikaPause.kt`、`MikaQuit.kt` |
| 设备体检 | 首启一次性体检→设备手册（7 节），装/卸应用增量刷新 | 首页横幅/任务提示词 | `knowledge/DeviceManual.kt` |
| 外观/语言 | 深浅色/强调色/背景皮肤/自定义 Logo、13 语言 | 设置›高级 | `settings/ui/LanguageScreen.kt`、`i18n` |
| 通知主动 | 通知监听→主动学习/提醒 | NoticeListenerService | `proactive/**`、`core/src/main/kotlin/com/wangzan101/mika/core/proactive/` |

## 3. 模块职责

### 3.1 `:app`（Android 应用，47 包按域归组）

| 组 | 包 | 职责 |
|---|---|---|
| UI 骨架 | `ui`、`ui/components`、`ui/theme`、`ui/viewer`、`ui/terminal` | MainActivity+Route 导航、自适应布局、玻璃卡片体系、文件查看器、工作区终端 |
| 对话 | `chat`（含 `chat/ui`） | 会话存储/分支/归档/项目、对话页 UI、派单转发 |
| 前台语音 | `wake`、`voice`、`voice/ondevice`、`frontdesk` | 唤醒服务/对话循环/浮层、STT-TTS 抽象与离线模型、Desk 工具执行 |
| 任务 | `task` | TaskService/TaskRun/TaskGate、定时调度、KeepAwake、回锁、并行座位、外部调度 |
| 手机能力 | `cap/phone`(a11y/display/setup/shell)、`cap/phonedata`、`cap/audio|image`、`cap/sandbox`、`cap/web` | 无障碍读屏/手势/注入、虚拟屏、无线调试配对、内置助手(Shizuku/root)、手机数据、媒体导出、沙箱宿主、网页接管 |
| 通话 | `calls`、`voicecall` | Telecom 绑定/待命/拨打/录音/纪要；应用内语音通话 |
| 浏览器 | `browser` | WebView 用户浏览器、站点登录态、下载、收藏 |
| 小应用 | `miniapp` | 小应用宿主 Activity、版本化数据(sqlite)、数据来源 |
| 扩展 | `skills`、`plugin`、`workflow`、`memory`、`knowledge`、`teach` | 技能导入、插件装载、流程引擎、记忆运行时、设备手册、示范教学 |
| 渠道 | `channel`、`wechat`、`telegram`、`discord`、`slack` | 渠道网关/保活 FGS/收发图片 |
| 电脑接入 | `mcp`、`shell`、`self` | MCP 服务与工具注册、内置助手进程(HelperProcess/HelperHub)、PainMod 自身页面请求 |
| 系统 | `a11y`、`assist`、`proactive`、`pocket`、`device`、`takeover`、`setup`、`selfcheck`、`about`、`backup`、`settings`、`download`、`export`、`record`、`card`、`media`、`files`、`i18n`、`web` | 无障碍服务、默认数字助理、通知主动、口袋守卫、锁屏解锁、接管、引导/配对、自检、更新/关于、备份、设置域、下载校验、导出、运行记录(OTLP)、共享卡片 UI(胶囊移除后保留)、媒体端口、网页 FileProvider、语言 |

### 3.2 `:core`（领域层，29 包）

| 包 | 职责 |
|---|---|
| `agent` | AgentLoop 主循环、TaskState/GateReason、SpeedFlags、步骤预算 |
| `frontdesk` | DeskTools/DeskWords/LlmBrain/FrontDesk：对话侧派单与纯语音确认 |
| `run` / `tool` / `assembly` | 运行账本(RunProvenance/Attendance)、工具契约与注册、装配 |
| `trigger` | TriggerEngine/TriggerDefinition：时间/条件/日历、窗口状态机 |
| `model` | ProviderConfig/ChatModel/TtsModel/SttModel 抽象、usage 账本 |
| `cap/{phone,sandbox,web}` | 手机工具契约、沙箱契约(testFixtures 与真机同套)、网页内核契约 |
| `device` | DeviceAccess 状态机、DeviceCredential(Pin/Password)、DeviceAccessStore |
| `safety` / `action` | 门控/确认(含 VoiceConsent 纯语音同意判定)、不可逆动作 |
| `mcp` | MCP 协议(RPC/工具清单)、mika_* 工具语义 |
| `personal` / `proactive` / `learn` / `prompt` / `knowledge` | 个人主会话、主动学习、经验/技能学习、提示词分层、知识模型 |
| `workspace` / `net` / `screen` / `search` / `self` / `remote` / `eval` / `export` / `calls` / `miniapp` / `general` / `capability` / `selfcheck` | 工作区/AtomicFiles、网络与明文拦截、屏幕语义、检索、SelfPort、远程任务、评测、导出、通话域、小应用域、通用件、能力探测、自检 |

### 3.3 `companions/relay/`（Go 网关）

- 单主人单设备反向网关：TLS 由反代终结；手机经 WebSocket 子协议 `mika-relay.v2` 出站连入；浏览器/CLI 请求经帧隧道转发到手机（`gateway.go`）。
- 只读 Web 控制台 `/app`：token 登录（HttpOnly cookie，≤16 会话/8h 空闲），只读对话与运行状态，不能操作任务（`console.go`、`docs/dev/anywhere.md`）。
- 配套 `companions/mika-feishu/`（飞书侧接入）、`companions/web/`。

### 3.4 `tools/`（Python 资产工具链）

| 工具 | 用途 |
|---|---|
| `sandbox/build-runtime.py` | 重建 `app/src/main/assets/runtime/rootfs.tar.xz`（proot rootfs，xz 已 noCompress） |
| `voice-models/publish.py` | 校验/发布离线语音包（catalog.json 含 sha256）到上游 Release |
| `models/refresh-catalog.py`、`mcp/build_catalog.py` | 模型服务商目录、MCP 目录/Logo 生成 |
| `i18n/translations.py` | 13 语言文案同步与校验 |
| `pull-logs.py` | 从 PainMod Logs 检查包拉取运行日志 |

### 3.5 CI/发布

- `.github/workflows/ci.yml` 四 job：`core`(JVM)、`cli`(Python+`:core:cliTest`)、`app`(单测+assembleDebug+androidTest 编译)、`relay`(Go test+`:core:relayTest`)。
- 发布为手工流程：assembleRelease → signReleaseApks（旧证书+发布密钥+`app/signing/mika.lineage` 换钥证明，密钥只在本机 `~/.gradle/gradle.properties`）→GitHub Release 上传（`docs/dev/release.md`）。

## 4. 入口清单

### 4.1 界面/导航

- `MainActivity`：唯一根 Activity。根页面 `Route.Chat` 或 `Route.Personal`（`personal_start` 且无指定会话）；`Route.*` 页面栈见 `ui/Navigation.kt`；onboarding 三步（Welcome→ModelSetup→PhoneSetup）。
- 全屏：`TakeoverActivity`(接管)、`WebTakeoverActivity`(网页接管)、`TerminalActivity`、`MiniAppActivity/ImportActivity`、`FileViewerActivity`、`SelfNotificationActivity`(自身页面)、`MikaAssistActivity`、`SelfCheckTargetActivity`。

### 4.2 服务（前台/系统绑定）

| 服务 | 类型 | 职责 |
|---|---|---|
| `.task.TaskService` | specialUse FGS | 任务执行中枢：虚拟屏、并行/排队、通知、KeepAwake、回锁 |
| `.wake.WakeService` | FGS | 唤醒词 KWS 监听、命中→WakeConversation |
| `.voicecall.VoiceCallService` | microphone FGS | 应用内语音通话保活 |
| `.calls.MikaInCallService` | BIND_INCALL_SERVICE | AI 电话绑 Telecom（UI=false） |
| `.calls.CallStandbyService` + `CallStandbyRecoveryJob` | FGS/JobService | 来电待命与恢复 |
| `.a11y.MikaAccessibilityService` | Accessibility | 读屏/手势/注入、自启恢复、锁屏手势解锁 |
| `.proactive.NoticeListenerService` | NotificationListener | 通知读取（主动学习/小应用数据源） |
| `.mcp.McpService` | FGS | MCP server（USB/WiFi/relay 三通道） |
| `.wechat/.telegram/.discord/.slack …Service` | specialUse FGS | 渠道长连接保活 |
| `.sandbox.SandboxService` | FGS | 沙箱进程宿主 |
| `.settings.ChatGptSignInService` | FGS | 账号登录流程 |
| `.assist.Mika{VoiceInteraction,Recognition,VoiceSession}Service` | 系统助理 | 长按电源键默认助理（锁屏不叫出） |

### 4.3 Receiver / Provider

| 组件 | 触发 | 行为 |
|---|---|---|
| `.setup.BootRestoreReceiver` | BOOT/TIME_SET/TIMEZONE/SCHEDULE_EXACT_ALARM 变化 | TriggerRuntime.rearm、助手恢复、MCP ensureRunning |
| `.wake.BootReceiver` | BOOT/QUICKBOOT | 自启唤醒监听+模型预加载 |
| `.task.TriggerAlarmReceiver` | 自定义闹钟 | goAsync→TriggerRuntime.fire→TaskService.startTrigger |
| `.task.ExternalScheduleReceiver` | 广播 `com.tongkumozu.app.SCHEDULE` | 外部脚本建计划（开关+限流+来源标记） |
| `.knowledge.PackageEventsReceiver` | 装卸/替换应用 | 手册 apps 节增量刷新 |
| `.setup.PairingCodeReceiver` / `.teach.TeachReceiver` / 通话两个 receiver | 配对码/教学/通话通知 | 各自流水线 |
| `.shell.HelperHandoffProvider` | 内置助手 Binder 交接 | 权限 `INTERACT_ACROSS_USERS_FULL` 保护 + uid/口令/APK 核验 |
| ShizukuProvider + 6 个 FileProvider | — | Shizuku 绑定；web/media/attach/report/miniapp/update 只读文件 |

### 4.4 电脑侧

- **MCP 客户端**：USB(adb forward+token)/Wi-Fi(HTTPS+token)/自托管 relay；工具 `mika_run_task/mika_wake_device/mika_unlock_device/mika_device_state` 等（`docs/mcp.md`）。
- **CLI+Skill**：与 MCP 共用手机任务服务（`docs/computer.md`）。
- **Web 控制台**：relay `/app` 只读。

## 5. 接口与数据结构

### 5.1 关键持久化（filesDir；敏感项经 KeystoreKeyCipher 加密）

| 文件/目录 | 写入方 | 内容 |
|---|---|---|
| `conversations/`、`projects`、`shared-drafts/` | ConversationStore/ProjectStore/SharedDraftStore | 会话轮次(Turn)、项目、共享草稿 |
| `triggers-v3.json` | FileTriggerStore | TriggerDefinition+窗口状态机 |
| `runs-v3.json`、`children-v3.json`、`outbox-v3.json` | RunStore/ChildRunStore/Outbox | 运行账本(StoredRun)、子任务、投递 |
| `usage-v1.json`、`run-metrics.jsonl` | UsageLedger/DetailedTraces | Token 用量、过程指标(可 OTLP 外发) |
| `settings/`（device-access.bin、McpSettings、PersonaStore、EnvVarStore…） | 各 Store | 解锁凭据/MCP 令牌/人格/环境变量（加密） |
| `memory/`、`task_memory/` | MemoryRuntime | 加密记忆（EncryptedMemoryFile） |
| `knowledge/`（device-manual.json/md、device-facts.json） | DeviceManualStore | 设备手册与体检事实 |
| `voice-models/` | 语音包下载器 | SenseVoice/Dolphin/Whisper 模型（catalog.json 按 sha256 校验） |
| `sandbox/`、`skills/`、`plugins/`、`web/`、`miniapps/` | 各域 | 沙箱状态、技能、插件、站点、小应用(sqlite) |
| `wake/pending_dispatch.json`、`audit/voice-confirm.log` | WakeConversation/TaskService | 挂起派单接续、纯语音确认审计（512KB 轮转） |
| `update-v1.json`、`update-mirrors.json`、`approvals.json`、`recommended-tasks-v2.json` | 更新/审批/推荐 | 各自状态 |
| shared_prefs（运行时生成，不入库）：feature_flags、onboarding、phone_setup、triggers、mika_pause、app_language | FeatureFlags 等 | 开关/引导/暂停/时区 |

### 5.2 关键数据结构

- `Turn`（role/text/status/runId/epoch）→ `ConversationStore.append(runEpoch)` 防删后复写。
- `TriggerDefinition`（schedule/clockType/calendarDays/conditionGoal/reminderText/miniapp*）+ `TriggerWindowState`（Claimed→Dispatched→ActionDispatched→Delivered/Failed/Skipped/Unknown）。
- `StoredRun`（runId/conversationId/triggerWindowKey/epoch/reply）→ 结果可追溯、可补写"结果不明"。
- `DeviceCredential`（Pin 4–16 位 / Password 4–64，用后擦除）+ `DeviceAccessResult.status`（`unlocked/wake_failed/dismiss_failed/credential_required/unsupported_keyguard/attempt_blocked/…`）。
- `DeviceAccessConfig`（enabled 远程开关 / localEnabled 本机开关 / kind / blocked / revision），文件加密原子写。
- `VoiceModelRef`（serviceId/modelId/capability）+ `catalog.json`（packs[].files[].sha256/size/license/upstream）。
- Provider 协议：OpenAI-compatible / OpenAI Responses / Anthropic / Gemini；语音：Doubao 流式 ASR、千问实时 ASR、系统 TTS、Realtime 通话（OpenAI `gpt-realtime-*` 等）。
- MCP：手机为 server（`mika_*` 工具），client 走 AndroidSandbox 进程调外部 MCP server；relay 隧道帧 `{Type,ID,Method,Path,Headers,Body,Status,Client}`。

### 5.3 依赖关系（模块间）

- `:app` → `:core`（唯一依赖方向）；`:core` 不依赖 Android（JVM 可测；testFixtures 供沙箱契约双端复用）。
- `companions/relay/` 独立（Go），仅与 `:app` 的 McpService/Web 控制台端点交互。
- `tools/*` 独立 Python，产出进 `app/src/main/assets`、`core/src/main/resources`、README 生成段（`gradlew updateReadme`）。

## 6. 外部集成

| 集成 | 方向 | 位置/契约 |
|---|---|---|
| 模型服务商（DeepSeek/千问/智谱/火山/OpenAI/Anthropic/Gemini/… 任一 OpenAI 兼容） | 出站 HTTPS | `core/src/main/kotlin/com/wangzan101/mika/core/model/` ProviderConfig；Key 经 Keystore 加密；可走全局代理 |
| 账号登录（ChatGPT 等） | 出站 | `settings/ChatGptSignIn*` |
| 语音识别/合成 | 出站+系统 | Doubao/千问实时 ASR；系统 Speech/TTS；离线 sherpa-onnx SenseVoice（AAR 内 `app/libs`，arm64 独占） |
| OCR | 离线 | ML Kit 文本识别（中/英模型随包） |
| 无线调试/Shell | 系统 | 无线调试配对→内置助手(HelperProcess, shell 身份)；Shizuku 兜底；无障碍手势兜底 |
| Telecom/InCallService | 系统 | AI 电话绑定、锁屏拨号 |
| AlarmManager/Boot/Package 事件 | 系统 | 定时任务与恢复 |
| GitHub Releases | 出站 | 应用内更新（`ApkUpdater`：同包名+更高版本+签名匹配）；语音模型包（上游 `wangzan101/Mika` voice-models，`DownloadUrls` 双基底） |
| 消息平台 | 出/入站 | 微信(本人私聊通道)/Telegram/Discord/Slack |
| 外部 MCP server | 出站进程 | AndroidSandbox 内运行 |
| OTLP（可选） | 出站 | `record/OtlpSender` 过程遥测 |

## 7. 关键业务流程

### A. 免提语音唤醒对话（wake）
```
BootReceiver/WakeService 启动 → KWS 循环(预缓冲600ms)
 → 命中: 回声校验(播报期)/插话判定 → WakeConversation.start()
 → 浮层三态: prepareOnDevice(warmUp≤30s) 灰→蓝紫 / 失败红+降级系统STT
 → 听(listenOnce, 电平+partial 双条件收句) → LlmBrain(45s超时)
 → 流式分句 TTS(最近400字回声滑窗) → 播报期可唤醒词打断/插话排队
 → 告别(先这样/退下)/12s 空轮收场 → 派单走 DeskTools→TaskService
```

### B. 任务执行（task）
```
入口: 打字/语音/渠道/MCP/定时/流程 → TaskService.start*(FGS)
 → TaskRun.execute: CPU锁(keepThroughEnd)+屏幕锁(keepScreenOn 开关)
 → assemblePhone: 虚拟屏(Display) + 内置助手 shell / 无障碍
 → assembleGate: shell 上线?被挪主屏?熄屏/锁屏?(授权则无人值守解锁,否则等用户,Unattended 10min 上限)
 → AgentLoop: 模型→工具(phone_*/web/sandbox/mcp/calls/memory/knowledge)
 → 结果: OutcomeJudge→RunStore→通知/语音开口(任务完成主动反馈四级链)→回锁(finishTaskRelock)
```

### C. 定时任务（trigger）
```
创建→TriggerRuntime.schedule(upsert+rearm, 引导精确闹钟权限)
 → AlarmManager(RTC_WAKEUP, exact? setExactAndAllowWhileIdle : setAndAllowWhileIdle)
 → TriggerAlarmReceiver(goAsync)→TriggerHandoffWake(60s CPU)
 → TriggerEngine.fire: 暂停?跳过 ; idleOnly? ; 条件检查→checked→动作派发
 → TaskGate(锁屏): Trigger 来源两开关任一+凭据/无障碍/守卫通知 → wake→dismiss→probe→enter → 执行 → 回锁义务(TaskRelock)
 → 账本: Delivered/Failed/Skipped/Unknown(补写"结果不明"进对话)
```

### D. 更新（about）
```
UpdateChecker(GitHub latest) → 自动下载(WiFi) → ApkIntegrity(size+sha256+官方URL+签名匹配)
 → UpdateReadyCapsule → 系统安装器(REQUEST_INSTALL_PACKAGES)
```

### E. 电脑接入（mcp）
```
USB: adb forward → McpService(HTTP+token) → mika_* 工具
Wi-Fi: HTTPS+token(自签/Conscrypt) ; Relay: 手机出站WS→网关→客户端帧转发
配对: 网关 init-owner-key → 手机端「允许远程」→ 每请求 Bearer 复核 + Origin 拒绝 + 失败冷却
```

## 8. 项目拓扑图

```mermaid
flowchart TB
  subgraph PHONE["手机（com.tongkumozu.app）"]
    direction TB
    UI["UI 层<br/>MainActivity: Chat(仪表盘)/Personal/设置/计划/浏览器/通话"]
    WAKE["WakeService + WakeConversation + WakeOverlay"]
    TS["TaskService (FGS specialUse)<br/>TaskRun × N + TaskGate + KeepAwake"]
    TRIG["TriggerRuntime + TriggerAlarmReceiver"]
    CALLS["calls: MikaInCallService / CallStandby / voicecall"]
    MCP["McpService (server) + mcpServers(client)"]
    CHAN["channel: Wechat/Telegram/Discord/Slack FGS"]
    A11Y["MikaAccessibilityService + Assist 系列"]
    HELPER["内置助手 HelperProcess (shell) / Shizuku"]
    VD["虚拟屏 Display × seats"]
    SANDBOX["SandboxService + proot rootfs"]
    DA["DeviceAccess(解锁) + PocketGuard(回锁)"]

    subgraph STORE["数据存储（filesDir，敏感项 Keystore 加密）"]
      CONV["conversations/ runs-v3 outbox-v3 triggers-v3"]
      SETTINGS["settings/ device-access.bin mcp-tokens persona env"]
      MEM["memory/ knowledge/ voice-models/ miniapps/ sandbox/"]
    end

    SYS["系统能力<br/>AlarmManager · Telecom · NotificationListener · KeyguardManager · WindowManager · PackageInstaller"]
  end

  EXT1["模型服务商 API<br/>OpenAI兼容/Anthropic/Gemini/Realtime"]
  EXT2["GitHub Releases<br/>APK 更新 + 语音模型包"]
  EXT3["电脑端<br/>MCP 客户端 / CLI+Skill"]
  RELAY["companions/relay (Go)<br/>单主人网关 + 只读控制台 /app"]
  EXT4["消息平台<br/>微信/Telegram/Discord/Slack/飞书"]
  EXT5["外部 MCP servers"]

  UI -->|"派单 DeskTools"| TS
  UI -->|"Route.Personal"| PERSONAL["personal: PersonalRuntime"]
  WAKE -->|"语音派单"| TS
  WAKE -->|"浮层 (TYPE_APPLICATION/ACCESSIBILITY_OVERLAY)"| SYS
  TRIG -->|"setExactAndAllowWhileIdle"| SYS
  SYS -->|"闹钟广播"| TRIG
  TRIG -->|"startTrigger"| TS
  TS --> A11Y
  TS --> HELPER
  TS --> VD
  TS --> SANDBOX
  TS --> CALLS
  TS --> DA
  DA --> SYS
  TS -->|"读写"| STORE
  WAKE -->|"读写"| STORE
  TS -->|"HTTPS"| EXT1
  CALLS -->|"HTTPS"| EXT1
  MCP -->|"USB/WiFi/Relay"| EXT3
  MCP -->|"出站进程"| EXT5
  CHAN <--> EXT4
  TS --> CHAN
  PERSONAL --> TS
  SANDBOX -->|"网络(可代理)"| EXT1
  A11Y --> SYS
  PHONE["更新器 ApkUpdater"] -.->|"检查/下载/校验/安装"| EXT2
  STORE -.->|"语音包下载+sha256 校验"| EXT2
  MCP <-->|"mika-relay.v2 出站 WS"| RELAY
  RELAY <--> EXT3
```

## 9. 文档一致性核对结果（2026-12-16）

核对方法：对照 `SettingsSearchIndex`/Manifest/服务代码/`companions/relay/` 与各文档逐一抽查。

**已确认一致**
- [architecture.md](architecture.md)（2026-12-11 现状）：模块总览、任务/主循环/工具/触发/前台/通话各节与代码对应；胶囊移除后的描述准确。
- [release.md](release.md) 与 `app/build.gradle.kts`（`signReleaseApks`、`mika.lineage`、密钥仅本机）一致。
- [assistant.md](assistant.md)（按胶囊移除后重写）、[capsule-controls.md](capsule-controls.md)（已标废弃）状态正确。
- [mcp.md](../mcp.md) / relay `CONSOLE.md`：三通道接入、token/Origin/冷却、只读控制台与会话限制与 `gateway.go/console.go` 一致。

**发现并已修复（本次）**
- `features.md` 两处失效链接 docs/readme/（该目录已删除）→ 改指 `../README.md`。
- `features.md` 顶部补「本定制版差异提示」：胶囊已移除、首页为设备仪表盘、设置为五类目（模型/行动/技能/人格/高级），旧路径按此映射。
- 本文（painmod-modules.md）登记进 [docs/dev/README.md](README.md)「先读」。

**确认存在差异、本次仅标注不改（原因：涉及整篇重写与逐条路径验证，风险大于收益；已用顶部提示兜底）**
- `features.md`「此刻的屏幕」整章（悬浮胶囊/扇形/胶囊设置）、「按住说话」的胶囊引用、「外观」的胶囊 Logo、「试一试」的星云描述（现为仪表盘）、「设置 › 偏好/能力/数据 › …」旧路径——均为上游残留，代码中胶囊相关实现已删除（仅存 `about` 的"更新就绪胶囊"同名概念）。

## 10. 计划大改的影响范围与风险

以下为近期讨论中明确指向的大改方向；每项给出影响面与风险，供排期评估。

### 10.1 首页信息架构（personal_start / 仪表盘 / 个人助手）
- **影响**：`MainActivity(MikaRoot 根路由、rememberPageStates keep)`、`chat/ui/{ChatScreen,ChatEmptyState,HomeDashboard}`、`personal/ui/PersonalAgentScreen`、`FeatureFlags(personal_start)`、备份引擎（`personal_start` 进导出 map）、`SettingsSearchIndex`、13 语言文案。
- **风险**：用户已有 `personal_start=true` 的配置迁移与预期管理；导航状态保存（Chat/Personal 常驻 keep）在根页替换时易丢草稿/滚动位；`SettingsPathTextsTest` 等路径文案测试连带失败；备份/恢复兼容。

### 10.2 语音链路（STT 选型 / 浮层三态 / 播报管线）
- **影响**：`wake/{WakeService,WakeConversation,WakeOverlay}`、`voice/{SystemSpeech,voice/model/*,ondevice}`、`app/libs/sherpa-onnx AAR`（仅 arm64）、`assets/voice-models/catalog.json`、13 语言 `voice_*` 文案、回声防自录守卫（`recentSpoken` 滑窗）。
- **风险**：机型/ROM 差异大（实测：小米系统识别残片、HyperOS 锁屏语义）；改收句/噪声阈值易回归「嗯/咳嗽关窗」「播报自录」；离线包下载完整性（sha256）与降级路径；battery（KWS 常驻）。

### 10.3 任务执行与锁屏解锁（TaskGate / DeviceAccess / 回锁）
- **影响**：`task/{TaskGate,TaskRun,TaskService,TaskRelock*,KeepAwake}`、`device/**`、`core/src/main/kotlin/com/wangzan101/mika/core/device/`、`core/src/main/kotlin/com/wangzan101/mika/core/safety/`、口袋守卫、`DuringWorkScreen` 设置项。
- **风险**：最高安全敏感——凭据注入（仅 PIN/密码，失败即停）、回锁义务与并行座位释放顺序、Doze/OEM 后台限制、`Unattended*` 超时语义；改动易造成"手机不回锁/任务卡等待解锁"。

### 10.4 发布签名与 Release 流水线
- **影响**：signReleaseApks（build.gradle.kts）、`app/signing/mika.lineage`、`about/{ApkUpdater,ApkIntegrity}`、`docs/dev/release.md`、CI（无密钥只出 unsigned）。
- **风险**：密钥丢失=老用户永久无法覆盖安装；换钥证明（v3 rotation, minSdk 28）流程不可简化；自动 tag→Release 若绕过签名校验会把 unsigned 当官方包（ApkUpdater 会拒装，但渠道口碑受损）。

### 10.5 设置 IA / 文案体系（13 语言）
- **影响**：`settings/ui/**`、`SettingsSearchIndex`、`strings*.xml` ×13、`tools/i18n/`、`SettingsPathTextsTest`/`StringResourcesTest`、`gradlew updateReadme` 生成段。
- **风险**：路径文案测试是回归网（CI app job 曾因此红）；翻译同步成本高；`SettingsScreenTest`（androidTest）断言联动。

### 10.6 通用缓解建议
- 每项大改先补 `:core` 纯函数测试 + 真机门禁清单（参照 `docs/dev/miniapps-acceptance-*` 格式）；发布前跑 `:app:clean` 干净构建（增量打包曾出现 ZIP 空洞）；Release 仅上传签名包，tag 与 Release 说明必须含提交号与版本号。

## 11. 快速索引（常用检索入口）

| 想找 | 从这进 |
|---|---|
| 工具集/提示词分层 | `core/src/main/resources/{prompts,tools,knowledge,skills}`；`core/src/main/kotlin/com/wangzan101/mika/core/assembly/` |
| 设置某项在哪 | `settings/ui/SettingsSearchIndex.kt`（path 即「设置›…」真实路径） |
| 服务生命周期 | `AndroidManifest.xml` + `MikaApp.kt`（组合根，~50 个 by lazy 组件） |
| 定时任务状态机 | `core/.../trigger/Triggers.kt` + `task/TriggerRuntime.kt` |
| 锁屏解锁状态机 | `core/.../device/DeviceAccess.kt`（status 枚举全集） |
| 语音浮层颜色/文案 | `wake/WakeOverlay.kt`（Tone 三态）+ `res/values*/strings.xml` `voice_*` |
| 更新与签名 | `about/ApkUpdater.kt`、`ApkIntegrity.kt`、`docs/dev/release.md` |
| 远程网关 | `companions/relay/{gateway,console}.go`、`docs/dev/anywhere.md` |
