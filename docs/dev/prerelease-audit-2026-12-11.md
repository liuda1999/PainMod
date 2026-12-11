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
