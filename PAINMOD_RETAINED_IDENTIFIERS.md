# PainMod 旧名称保留项 / 高风险标识清单（正式交付物）

> 本清单列出「PainMod / 痛苦模组」改名中**有意保留旧名**的全部标识，逐项给出位置、保留原因与验证方式。
> 规则依据：包名、applicationId、namespace、包目录、类全限定名、签名配置、依赖坐标、权限/action、数据库/schema、SharedPreferences key、native 库名、ABI、协议/文件格式、上游 URL、Logo 图片文件名一律不改。

## 一、包与目录

| 标识 | 位置 | 保留原因 | 验证方式 |
|---|---|---|---|
| `com.wangzan101.mika` | app/build.gradle.kts:15 namespace、全部 package/import/包目录（app/src、core/src、aidl） | 包名/namespace/包目录禁改 | `git grep -c 'com\.wangzan101\.mika'` ≈ 22533 |
| `com.tongkumozu.app` | app/build.gradle.kts:19 applicationId | applicationId 禁改 | 逐行核对 |
| `include(":core", ":app")` | settings.gradle.kts:20 | 模块目录名不含旧名以外需改项 | 只读核对 |

## 二、类全限定名（25+，未改）

`MikaApp`(MikaApp.kt:92)、`MikaAccessibilityService`、`MikaVoiceInteractionService`、`MikaVoiceSessionService`、`MikaRecognitionService`、`MikaAssistActivity`、`MikaInCallService`、`MikaQuit`、`MikaPause`、`MikaPauseControl`、`MikaLinks`、`MikaDialog`、`MikaLogo`、`MikaTheme`、`MikaSwitch`、`MikaButton`、`MikaCard`、`MikaTextField`、`MikaColors`、`MikaIcons`、`MikaMotion`、`MikaShapes`、`MikaRoot`、`IMikaShell`（aidl 接口）、`MikaQuitTest`、`OneMikaWordingTest`、`MikaActions`、`MikaAppReadAloudTest` 等。
保留原因：类全限定路径禁改；Manifest 注释明示「全名不能改，系统设置里存着它们」。
验证：`git grep 'class MikaApp'` 等逐类在位。

## 三、资源 key / 主题（未改，仅改值）

`Theme.Mika`（values/themes.xml、values-night/themes.xml）、`miniapp_ui_by_mika`、`tool_mika_open_screen` 等全部 `tool_mika_*`/`tool_set_*` key、`app_name`（值已为「痛苦模组」，translatable=false，values/strings.xml:20）。
验证：`git grep 'Theme\.Mika'` = 7；StringResourcesTest 结构断言。

## 四、自身工具名 / 模型协议（未改）

`mika_status`、`mika_user_page`、`mika_open_screen`、`mika_open_file`、`mika_notify`、`mika_copy`、`ask_mika`、`mika-ask`、`<mika-source-badge>`、`--mika-fg`、`--mika-accent`、`app.mika.local`、`lib.mika.local`、`mika-ui.js/css`、`.mikaapp` 扩展名、`mika_request`（历史设计稿）。
保留原因：模型工具注册名与小应用格式协议。

## 五、沙箱 / 系统协议变量（未改）

`MIKA_BRIDGE`、`MIKA_TOKEN`、`MIKA_DISPLAY_ID`（assets/sandbox/mika 与 shell 脚本、AIDL 调用方约定）。

## 六、签名配置（禁改）

`app/signing/mika.lineage`、gradle 属性 `mikaReleaseStoreFile`/`mikaReleaseStorePassword`/`mikaReleaseKeyAlias`/`mikaOldStoreFile`、环境变量 `MIKA_RELEASE_STORE_PASSWORD`（app/build.gradle.kts:162-195）。

## 七、native 库与发布产物（禁改）

`libmikarun.so`（jniLibs/arm64-v8a）、`app/src/main/cpp/mikarun/mikarun.c`、发布产物命名 `mika-<版本>-gpl-sources.tar.gz`、`Mika-v<版本>.apk`（Releases.kt 回退 URL 与 docs/dev/release.md 流程）。

## 八、上游 URL（指向真实上游仓库）

`https://github.com/wangzan101/Mika`（README/译文徽章与链接 ×225、MikaLinks.REPO/REPO_LABEL/LATEST_RELEASE_API、FunAsrProtocol.DEPLOY_GUIDE、语音包 `voice-models-v1` release 地址、User-Agent 内 URL、strings_mcp.xml 26 处安装指南 URL——本清单生成前已统一还原为此上游名）。

## 九、CLI 配套包（整体保留）

`companions/mika`（pyproject 包名 `mika-phone-cli`、命令 `mika`、`scripts/mika_cli.py`、`scripts/mika_desk/`、`mika_notifications.py`、`tests/test_mika_cli.py`、SKILL.md `name: mika`）、`companions/mika-feishu/`、`companions/relay/`。包内英文显示文案策略见人工确认项。

## 十、插件 / 评测 / 历史文档 / 归属

`plugins/com.mika.purge-lite`、`plugins/mika.translate`（插件 ID 与目录）、`eval/tasks`（评测资产）、`openspec/changes`（历史规格）、`docs/design/prototypes`（历史设计稿，人工确认项）、`NOTICE`、`licenses/THIRD_PARTY_NOTICES.md`、`tools/mcp/*.py` 版权行 `Copyright (c) 2026 Mika authors`、`.github/workflows/mika-test-apk.yml`（CI 文件名，人工确认项）。

## 十一、协议内嵌词（禁改）

`configure-mika`（技能注册名，core/src/main/resources/skills/configure-mika/SKILL.md frontmatter name）、`mika_logo.png`（pyproject 数据文件）、唤醒词常量 `AndroidSelfCheck.kt:861 "你好米卡"`（与关键词模型词表绑定）。

> 本地化变体验证（2026-12-11）：全仓字节级/grep 复核——`ミカ`（日）、`미카`（韩）、`Мика`（西里尔）均 **0 命中**；波斯语 `میکا`（双 YEH 码位 U+064A/U+06CC）在 values-fa 34 文件 306 处已全量替换为 PainMod（残留=0，8 字节精确搜索验证）。

## 十二、Logo / 图片文件名（约定不改）

`app/src/main/res/drawable-nodpi/mika_launcher_art.png`（引用链：AndroidManifest android:icon → @mipmap/ic_launcher → adaptive XML → @drawable/mika_launcher_art）；`docs/media/*` 图片文件名。53 张图片 SHA-256 与基线一致（复现命令见 PAINMOD_CHANGE_MANIFEST.md）。
