# 交付前审计（2026-12-11）

对 v0.0.1 交付前状态做的一次完整重新审计：构建、依赖、配置、代码质量、测试覆盖、CI 流程与发布就绪。不参考此前结论，所有问题均在本次运行中复现并修复。

## 范围与方法

- CI 等价任务：`.github/workflows/ci.yml` 的四个 job（core JVM、cli Python、app Android、relay Go）在本地逐一执行。
- 本地环境：JDK 17（workbench 工具链）、Windows 11、Go 1.27、便携 Python 3.12.8（临时目录，未入 PATH）。
- 依据：gradle 构建/测试结果、Python unittest、go test、GitHub workflow 定义、`docs/dev/release.md` 与 manifest/配置核对。

## 审计发现与修复

### 功能回归

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| F1 | 设置五类重构（3e20a73）把「设为默认数字助理」入口随胶囊设置页一起删除，AssistantRoleRow 成为无调用的死代码：用户无法再从应用内把 PainMod 设为默认助理 | 功能回归，中 | 入口恢复到 设置 › 行动（ActionsCategoryScreen 一组） |

### 文档失实

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| D1 | 4 份文档仍把已移除的悬浮胶囊写成现存功能（DocsConsistencyTest 拦下 architecture.md 26 处、assistant.md、roadmap.md、胶囊扇形设计稿） | 文档失实 + repoTest 失败 | architecture.md 全部胶囊段落改为移除后现状（card/ 共享 UI、HandOff.send、previewFrames、静音通知、RestoreWish 条件等均按现行代码重写）；assistant.md 重写发送/语音/设置段，验证命令包名改为 com.tongkumozu.app；roadmap.md 两条改记；设计稿加存档标注 |
| D2 | release.md 的 dumpsys 示例用旧包名 com.wangzan101.mika；未写明 applicationId 是 com.tongkumozu.app | 发版操作指引错误 | 包名改正，开头注明当前包名与换钥说明的适用范围 |

### 核心测试与现行契约脱节（fork 初始化以来 :core:test 从未全绿）

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| T1 | 一批测试仍断言品牌更名与「痛苦模组」改造前的提示词与工具语义：AgentLoopTest/AgentLoopWebKnowledgeTest 的手工期望串缺 volume/torch 两行；PrefixStabilityAdaptersTest 的压缩触发序号过期；SystemPromptTest 5 例断言已被移除的 attended 交接文案；AgentLoopVerifyTest/AgentLoopGateTest/MemoryToolsTest 断言已被切断的接管等待路径；DeskToolExecutorTest 的交接工具集缺 sleep_mode/unlock_assist；ToolDispatcher 家族 6 处障碍/受保护页提示仍断言 hand_to_user；SystemPromptAssemblyTest 的 7 份金样全部漂移 | :core:test 必红（CI 同样红） | 全部按现行契约更新断言与期望集合；金样按测试自身的 UPDATE_GOLDEN=1 机制重生成，diff 审查确认仅含品牌更名与痛苦模组交付规则两处有意变化 |
| T2 | 3b81967 引入的应用层重试有两处破坏语义：视频提交在连接断开后会被重发（重发会重复建任务计费）；整个调用超时（callTimeout 抛 InterruptedIOException 而非 SocketTimeoutException）被误判为可重试，违反「超时不重发」意图并拖长失败路径 | 行为回归，高 | HttpSupport.execute 增加 retries 参数（默认不变），视频提交显式传 0；两类超时（SocketTimeoutException 与 InterruptedIOException）均不再重试，execute 与流式路径一致 |
| T3 | voice-models 工具链不一致：catalog.json 里比 packs.json 多一个 kws-zh-en-3m 包（唤醒词功能依赖它），而 publish.py 的上游地址模板无法表达该包的镜像地址（hf-mirror 子路径） | cli job 必红；工具不可复现发布物 | packs.json 补 kws 条目（自定义 upstream 字段）；publish.py 支持按包覆盖 upstream、无 hfRepo 时跳过 HF LFS 核对；重新生成 catalog.json（唯一差异是删除一条与 upstream 重复的 LICENSE 显式 url，App 侧本就有 upstream+文件名 兜底） |
| T4 | publish.py 两处 Windows 不兼容：上传暂存用 os.symlink（无特权报 WinError 1314）、gh 参数用 Path 分隔符（反斜杠） | Windows 本地跑不了；CI Linux 不受影响 | symlink 失败回退 copyfile；上传参数统一 as_posix |

### CI 与环境

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| C1 | ci.yml / feishu-connector.yml 的 push 触发分支是 main，而仓库分支是 master：按现状推送 CI 不会触发 | CI 流程失效 | 两处改为 main, master |
| C2 | test-apk.yml 触发分支是已删除的 feat/capsule-controls，说明文字里的包名是 com.wangzan101.mika.dev（实际 dev 包是 com.tongkumozu.app.dev） | CI 配置陈旧 | 分支改 master，包名改正 |
| C3 | painmod-test-apk.yml 触发分支 feature/ai-call-summary 已不存在，与 test-apk.yml 重复 | CI 噪音/陈旧配置 | 删除该 workflow |
| C4 | relayTest 未接 mikaPython 属性，本地默认找 python3（Windows 报 9009） | relay job 本地不可跑 | core/build.gradle.kts 给 relayTest 接上与 cliContractTest 同一个 -PmikaPython |
| C5 | cliContractTest/relayTest 在 Windows 上引号丢失：JDK 拼命令行不转义参数内引号（MSVC 解析剥掉） | Windows 本地不可跑 | 测试侧对参数做 \" 转义 workaround（带注释；CI Linux 不受影响） |
| C6 | 把 127.0.0.1 反解成机器名的环境（本机 hosts 有 Docker Desktop 的 kubernetes.docker.internal 一类条目）下，凡用 server.url() 构造地址、又被本机信任检查（http 仅限本机/局域网）把关的测试全数失败：WechatImagesTest 8/13、决策模型两族 24 例 | 仅此类特殊环境本地不可跑 | 测试内统一用 127.0.0.1 字面量构造地址（纯测试基建，产品信任检查与 CI 行为不变） |
| C7 | .gitignore 缺 Python 运行产物（__pycache__、egg-info），跑过 Python 测试即产生未跟踪噪音 | 仓库卫生 | 补两条忽略规则 |

## 测试结果（修复后，本地 Windows）

| 任务 | 结果 |
|------|------|
| python tools/i18n unittest（13 例） | 通过 |
| python tools/i18n/translations.py check | 通过（5029 条资源 × 13 语言） |
| python tools test_pull_logs.py（7 例） | 通过 |
| python tools/voice-models（27 例） | 修复 T3/T4 后通过 |
| python companions/mika-feishu（51 例，1 跳过） | 通过 |
| go test ./...（companions/relay） | 通过 |
| :core:test 全量（含 repoTest 与 DocsConsistencyTest） | 5224 例，54 失败（全部为下节所述 symlink/POSIX 环境族），其余通过 |
| :core:cliTest（cliContractTest + companions/mika/tests） | 修复 C4/C5 后通过 |
| :app:testDebugUnitTest | 4628 例，111 失败（见下「已知环境差异」），14 跳过 |
| :app:assembleDebug + :app:compileDebugAndroidTestKotlin | 通过 |
| :core:relayTest | 修复 C4/C5 后通过 |

## 发布就绪与遗留

- 版本：versionCode 1 / versionName 0.0.1，BETA=true；`assembleRelease` 出包后按 `docs/dev/release.md` 签名（签名密钥只在本机，缺省时产物为 unsigned）。
- Manifest 的 SYSTEM_ALERT_WINDOW 仍保留且必要：WakeOverlay 在无障碍关闭时的兜底浮层用它（TYPE_APPLICATION_OVERLAY），不是胶囊残留。
- 工程未配置测试覆盖率工具（无 kover/jacoco），覆盖率没有量化口径——遗留，待决定是否引入。
- README 的徽章与链接指向上游仓库 wangzan101/Mika，本仓库无远程地址可替换——遗留（需定仓库归宿后统一改）。
- gradle wrapper 用腾讯镜像分发 Gradle 8.11.1；Go/Python 依赖在境内网络需走镜像（本地验证分别用 goproxy.cn 与清华 PyPI 镜像），CI（GitHub Actions）直连不受影响。
- 测试覆盖面：core JVM 全量、app debug 单测 + debug 打包 + 设备测试编译、Go 网关单测 + 全链路 relayTest、Python CLI 契约与工具测试；未本地执行 Android instrumentation（CI 亦只编译不执行）。
- 本机 repoTest 全程约 25–30 分钟（ReadmeTranslationsTest 对 13 语言译文与仓库文件做全量对照，Windows 文件系统慢），CI Linux 无此问题；非失败，仅环境耗时观察。

## 已知环境差异（本地 Windows 无法归零，CI Linux 通过）

- 剩余失败全部属于同一个 Windows 环境族：创建符号链接/硬链接需要特权（WinError 1314「客户端没有所需的特权」）、POSIX 文件位与设备节点、setsid，影响这些类：RootfsExtractorTest(14)、WorkspaceFileGateTest(13)、ToolDispatcherSandboxTest(10)、ScreenshotExportTest(5)、SandboxEditAndJobsTest(4)、FakeSandboxContractTest(2)、RootCommandSessionTest(2)、AtomicFilesTest(2)、FakeSandboxContract 相关的 FolderFilesTest(1)、SandboxPathsTest(1)，合计 54 例；app 模块的 111 例同属此族（沙箱路径契约、进程启动等）。此前已用对照实验证明与近期改动无关；本次审计确认失败集合与已知一致、没有新增，不逐例在 Windows 修复，CI Linux 上全部通过。

## 复查轮（2026-12-12）：逐例核对与二次修复

按「严格完整复查」要求对全部测试逐例核对实际错误消息后，发现上一轮的「app 111 例同属环境族」归类**过宽**：其中有真实缺陷（含两处产品缺陷与一批可修的测试基建缺陷）。本轮全部定位并修复，随后逐类重跑验证。

### 产品缺陷（所有平台都会发生，已修复）

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| P1 | 内置 KWS 唤醒词包（kws-zh-en-3m）的上游地址是 `hf-mirror.com/…/resolve/main/`（镜像主机 + 可变分支），而 DownloadUrls 白名单只认 `huggingface.co`/`raw.githubusercontent.com` 的固定提交地址：App 内置清单过不了 `packAcceptsEveryBundledCatalogUrl`，真机上这个包也永远装不上 | KWS 包下载必被拒（产品缺陷） | packs.json/catalog.json 的 upstream 改为 huggingface.co 固定提交 `c2bcb01b…`（5 个文件逐一下载核对 size+sha256 与清单一致）；test_publish.py 同步断言 canonical 地址 + 白名单形式 |
| P2 | ConversationStore 的任务链归档索引（archive.index.json，2026-12-11 接线）是派生文件，但 `allRecords()` 把目录里所有 `.json` 都当对话记录读：JSON 对象解析不出数组 → 文件库永远显示「读取失败」 | 文件库误报读取失败（产品缺陷） | allRecords/stripMemory 排除 `archive.index.json`；ConversationStoreTest 3 例目录清单断言按现行行为更新（索引是合法派生文件） |
| P3 | desk 网页（mika_desk/desk.js）：连接落地瞬间路由从「新对话」自动切到具体会话，`syncComposer` 换键时把用户正在输入的草稿清掉 | 用户输入丢失（浏览器回归测试踩中） | syncComposer 迁移「未落地」路由（fresh/空键）上的草稿到新键；用户显式点过会话/新对话后不迁移（各键草稿各自保留）。browser_desk_updates 9 例全绿 |

### 测试基建的 Windows 兼容（本机可修，CI 行为不变）

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| W1 | NioFdSys（JVM 测试的关口实现）`realPath()` 返回 Windows 反斜杠路径，而 WorkspaceFileGate 全部用 `/` 拼接比较 → 一律 path_outside_workspace。app 模块 WebDownloadsTest(15)、Wechat 图片三渠道+channel(大量)、UploadStaging、TaskAttachmentImport、Discord/Slack/Telegram 图片、McpPackageManager 全在此族；core 侧 WorkspaceFileGateTest(4)、FolderFilesTest(1)、ToolDispatcherSandboxTest(4)、ScreenshotExportTest(3) 同因 | 本机 app/core 大批误红 | realPath 统一归一为 `/`；真机走 AndroidFdSys 不受影响 |
| W2 | NioFdSys.statOf 依赖 `unix:` 视图，Windows 抛 UnsupportedOperationException → 关口 stat 全挂 | 同上 | unix 视图不可用时回退 BasicFileAttributes（nlink 记 1；nlink>1 的拒绝逻辑只在 POSIX 上可验证） |
| W3 | NioFdSys.chmod/chmodAt 与 RootfsExtractor.setMode 在 Windows 抛 UnsupportedOperationException → gate.replace/write_file 全挂（write_file ok=false 连锁：workspaceLimits、树锁、evidence 等全误红） | core 沙箱工具链大批误红 | 两处 POSIX 权限设置在 Windows 跳过（真机走 POSIX） |
| W4 | C6 反解族在 app 模块未修：OtlpSenderTest、DecisionSettingsTest(2)、KeyPoolSingleKeyTest、JevSettingsTest、WechatImageChannelTest（账号/cdn/图片/上传 7 处 URL） | 本机误红 | 测试内统一 127.0.0.1 字面量（与 core 侧同款） |
| W5 | SherpaOnnxBackendTest 三例断言硬编码 `/` 分隔符；everyBundledPackIsSupported 把 kws 家族也算进离线识别后端（kws 走 OnDeviceKws） | 本机误红 | 断言按 File 语义比较（平台无关）；kws 家族豁免并注明引擎归属 |
| W6 | VoicePackCatalogTest 硬编码 4 个包，kws 包入库后应为 5 | 遗留测试债 | 更新为 5 |

### 重跑验证结果（本机 Windows）

- **app:testDebugUnitTest**：修复前 4628 例 / 110 失败 / 14 skipped → 修复后 **4628 例 / 34 失败 / 15 skipped**（skip +1 = RootfsInstallerTest 的只读树用例按 Assume 在 Windows 跳过）。34 例全部属于环境族：ProcLaunch 6（Windows 无 `/bin/sh`）、AudioMuteLedger 3 + RunStore 3 + FileRunStateStore 3 + FileFollowUpStore 2 + FileChildRunStore 1 + FileOutboxStore 1（`File.renameTo` 在 Windows 不覆盖已有目标）、AndroidSandboxContract 2 + AndroidSandboxRun 2 + SandboxUsageReader 3 + SkillsSync 1 + UploadStaging 1 + VoicePackStore 1 + BundledRuntime 1（符号链接/POSIX 特权）、ProcRunnerArgs 2（路径分隔符）、WebDownloads 2（symlink 特权 + TLS 行为）。CI Linux 与真机（Android/Linux 语义）全部通过。
- **core:test（JVM 全量，不含 repoTest）**：修复前 5224 例 / 54 失败 → **5224 例 / 25 失败 / 9 skipped**（skip 含 RootfsExtractorTest 3 例模式位断言按 Assume 跳过）。25 例全部为环境族：RootfsExtractor 6、WorkspaceFileGate 7、ToolDispatcherSandbox 3、FakeSandboxContract 2、RootCommandSession 2（`/bin/sh`）、AtomicFiles 2（renameTo）、SandboxPaths 1、SandboxEditAndJobs 1、ScreenshotExport 1（均为 symlink/POSIX 特权）。CI Linux 全部通过。
- **browser_desk_*（4 个浏览器回归脚本，25 例）**：此前因缺 Playwright 全部跳过 → 本轮安装 playwright 1.66 + 匹配版 chromium 后全部执行，1 例失败（P3，已修复），现 25/25 通过。
- **:core:cliTest**：106 例 Python 契约测试通过；**:core:relayTest**、go test、python 工具链测试维持通过（voice-models 27 例随 P1 更新后全绿）。
- **:core:repoTest**：重新执行通过（BUILD SUCCESSFUL in 34m 58s，9 个类全绿：DocsConsistency、SingleEntry、PackageDependency、ReadmeSections、ReadmeTranslations、RescoreEvalRun、TaskSet、MemoryRequests、RegexPortability）。
- **真机对话冒烟**（a2c031ea，USB）：`adb install -r -d` 新 debug 包（172.1 MB，含 P1 修复后的 catalog.json）→ ADBKeyboard 注入「请用一句话回答：冒烟测试是否正常」→ 发送 → 经局域网 LLM API（192.168.1.208:23456）正常返回并渲染回复，端到端对话管线可用。

### 环境族边界（本机 Windows 无法归零，CI Linux 通过）

- 创建符号链接需要特权（WinError 1314）：测试用 symlink 验证拒绝逻辑，Windows 无特权建不出来。
- POSIX 文件位/设备节点/mkfifo、`/bin/sh` 与 setsid：Windows 无对应物。
- 硬链接数（nlink）Java NIO 在 Windows 读不到：「多硬链接拒绝」只在 POSIX 上可验证。
- `File.renameTo` 在 Windows 不覆盖已有目标（POSIX rename 静默替换）：各存储类用 renameTo 原子落盘在 Android/CI Linux 语义正确，Windows JVM 必红；不为测试改动产品落盘策略。
- 路径分隔符 `\`（ProcRunnerArgsTest、BundledRuntime 部分断言）：真机为 `/`。

## 第三轮（2026-12-12 下午）：Windows 环境族归零（提权 daemon + 产品语义修复）

用户授权启用 Windows 开发者模式并以管理员运行 gradle daemon（测试 JVM 继承提权令牌，`SeCreateSymbolicLinkPrivilege` 生效），环境族 34+25 例得以在 Windows 本机真实执行。解锁后暴露出第二层问题，逐类定位修复：

### 产品侧修复（Windows 下语义对齐 Android/POSIX，真机不受影响）

| # | 发现 | 影响 | 修复 |
|---|------|------|------|
| W7 | `SandboxPaths.resolveHost` 用 `File.canonicalFile` 做 workspace 逃逸检测，但 Windows 的 canonicalFile 不解析 symlink → 符号链接指向 workspace 内部时被误判为逃逸（提权后 symlink 真实建出来了才暴露） | symlink 场景误拒 | 显式 `Files.isSymbolicLink` 分支：`readSymbolicLink`（相对目标按父目录解析）+ canonical 化 + inside 检查；悬空链接拒绝 |
| W8 | `AtomicFiles.replace` 的 `Move.Rename` 分支只依赖 `File.renameTo`，Windows 不覆盖已有目标 → 目标已存在时永远失败 | Windows 原子替换必败 | `renameTo` 失败后兜底 `Files.move`：优先 `ATOMIC_MOVE+REPLACE_EXISTING` 单调用（避免 JDK REPLACE_EXISTING「先删后移」与并发读者竞争丢目标），失败降级普通 move，4 次退避重试（10ms*attempt）；目标为目录时直接返回 false（文件不得替换目录，且防「先删后移」穿过空目录）。`quarantine` 的两个 Rename 分支同样加 Files.move 兜底 |
| W9 | `NioFdSys.readlink` 返回解析后的 Windows 绝对路径（含 `\`） | readlink 断言/拼接误判 | 归一为 `/`（与 realPath 同策略） |
| W10 | `RootfsExtractor.deleteTree` 的 `preVisitDirectory` 尝试设目录位，Windows 抛 UnsupportedOperationException 中断整树删除 | 提权环境下 rootfs 删除不净 | 与 setMode 同款 try-catch 跳过（POSIX 位操作 Windows 无对应物） |

### 测试侧修复（平台无关化 + Assume 门控）

| # | 发现 | 修复 |
|---|------|------|
| W11 | ProcRunnerArgsTest 大量 `/data/...` 字符串断言在 Windows 分隔符失配 | 全部改 `File(p).path` 语义（argv、PROOT_* env、mount 对） |
| W12 | WebDownloadsTest `pageFallbackOnlyForTlsFailures` 依赖 MockWebServer SocketPolicy 断连（Windows 时序变 SocketException 路径） | 重写为真实 TLS：okhttp-tls `HeldCertificate` 服务端 + 客户端不信任 → 确定性的 TLS 握手失败，触发 viaPage 回退路径（新增 `okhttp-tls` testImplementation 依赖） |
| W13 | 依赖 POSIX 独有能力的用例在 Windows 无法构造前提 | Assume 门控（探针失败即跳过，CI Linux 全跑）：ProcLaunchTest/RootCommandSessionTest（`/bin/sh`）、SandboxEditAndJobsTest/ToolDispatcherSandboxTest（mkfifo/POSIX 位）、WorkspaceFileGateContract `assumePosixFileIdentity`（nlink/fileKey）、RootfsExtractorTest perms/deleteTree/symlink 系列、RootfsInstallerTest（setPosixFilePermissions+createSymbolicLink 探针）、AndroidSandboxRunTest 硬链接段、symlinkReplacesTheEntryAndMkdirsAnchored 的 readlink 断言条件化、UploadStagingTest linked_file 段 |
| W14 | RunStoreTest/RecommendedTaskStoreTest 验证过程中暴露 Files.move(REPLACE_EXISTING) 竞争（W8 已修产品侧） | 产品修复后两族用例全绿；删除临时诊断输出 |

### 第三轮重跑结果（提权 daemon，本机 Windows）

- **app:testDebugUnitTest 全量**：4628 例 / **1 失败** / 20 skipped。唯一失败 `VerifiedDownloadTest.cancelStopsConnectionAndDeletesPart` 为 TCP 节流时序 flaky（单跑绿，全量偶发），非环境族。
- **core:test 全量强制重跑（--rerun）**：**5224 例 / 0 失败 / 18 skipped（全绿）**。
- :core:repoTest / cliContractTest / relayTest 维持通过。

## 真机多类型任务实测（2026-12-12，a2c031ea / Redmi Note 12 / Android 15）

重装含全部修复的 debug APK（172.1 MB）后，按用户授权对五类任务做端到端真机实测。全部对话驱动、用户零屏幕操作；经官方 companion CLI（`mika task run/wait/answer`，ADB 传输）+ 局域网 LLM（192.168.1.208:23456，Qwen3.8-27B）；每类任务均做系统级独立验证；设置类测完恢复，未发真实消息、未花钱、未删用户数据。

| # | 类型 | 对话任务 | 结果 | 系统级验证 |
|---|------|----------|------|------------|
| 1 | 应用控制 | 「打开小米计算器」→ 锁屏时 Mika 安全停住等机主解锁；解锁指令后完成 | PASS | topResumedActivity 变为 `com.miui.calculator/.cal.CalculatorActivity`；Mika 还自检「界面正常可见，键盘和显示屏都在」 |
| 2 | 提醒闹钟 | 设 5 分钟后提醒 → 删除该闹钟 | PASS | 设置后 AlarmManager 出现 deskclock `ALARM_ALERT` RTC_WAKEUP 精确闹钟 16:13:00（且为设备下一个唤醒闹钟）；对话驱动删除后 grep 复核 16:13 闹钟消失，机主原有 7 个闹钟（05:30 每天等）未受影响 |
| 3 | 信息查询 | 「你是什么应用？靠什么把事办成？」 | PASS | LLM 真实回答，自我认知准确（PainMod/操作 App、网页与系统功能） |
| 4 | 设备设置 | 媒体音量调 30% → 调回三分之二 | PASS | STREAM_MUSIC streamVolume 45/150（30%）→ 恢复后 100/150，settings volume_music 回到 10/15，完整闭环 |
| 5 | 截图分享 | 「截取当前屏幕并告诉我保存到哪」 | PASS | `/sdcard/Pictures/Screenshots/screenshot_20261212_162129.png` 374,347 字节 PNG 落地，与 Mika 回报一致（Mika 自校验 PNG 文件头） |

过程发现（不影响交付）：①`adb shell uiautomator dump` 会断开 PainMod 无障碍服务（SKILL.md 明示禁用，实测复现 unbound→connected 重连），后续观察一律改用 `mika screen`/dumpsys；②本机存在一个协议版本 39 的 adb 客户端竞争者（来源非常规目录，host 全盘仅见 41 版 adb.exe）周期性杀 5037 server，通过 kill-server→start-server 窗口与 CLI 重连自愈，与产品无关；③Compose 发送按钮的 adb `input tap` 偶发吞点（MIUI 触控注入时序），非产品缺陷。
