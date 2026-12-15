# 阶段性开发记录 · 2026-12-14 ~ 2026-12-15

> 范围:v0.0.1(独立版首发)→ v0.0.2(荣耀实机适配)。覆盖语音链路四问题修复、CI 链修复、
> 独立版定位改造、交付前验收与发布。本文件是阶段总结,细粒度的历史见同目录更早的日期文档与 git log。

## 1. 语音链路:荣耀实机四问题(v0.0.2,提交 6fb75f8)

用户在荣耀(HONOR,Android 17)新机上实测发现四个问题,均定位修复:

| 问题 | 根因 | 修复 |
|---|---|---|
| 语音不支持/不兼容时无提示 | 语音包缺失只有低频系统通知,点击只进应用首页 | 三通道主动引导:①首页唤醒就绪横幅(WakeService 暴露 speechReadiness StateFlow:MissingModel/MicDenied/Ready),②唤醒通知带 EXTRA_OPEN_VOICE_MODELS 直达语音模型设置页(MikaRoot 新增尾参传递),③对话浮层提示(识别连续失败 8 轮收场时、TTS 引擎不可用时,各提示一次)。文案 13 语言(wake_voice_pack_banner / voice_model_missing_hint) |
| 反复呼唤唤醒词无响应 | 与上同源:KWS 引擎因语音包缺失未在监听(服务 15s 重试,用户侧表现即唤不醒) | 随上修复;装包后服务自动就绪 |
| 锁屏判定失效、解锁「没动作」 | ①只看 isKeyguardLocked,荣耀锁屏通知页/AOD 漏判;②上滑只在有 shell(Shizuku/root)时执行 | ①锁屏改多信号并集(锁屏标志 ‖ 设备锁 ‖ 息屏);②无 shell 时用无障碍手势上滑(ScreenAccessibility 的 gesture,PowerManager 亮屏 + dispatchGesture 82%→30%),不需要 Shizuku/root |
| 体检手册每次启动重扫 | ①每次启动都走「体检中→完成」横幅流程;②荣耀不在品牌白名单,device 节反复误判重刷 | ①DeviceManualStore.survey(showBanner) + needsFullSurvey 短路:已生成且指纹/版本未变秒回 Done;②白名单扩展(HONOR/荣耀/OPPO/vivo 等)+ 内容级对比兜底;③手册头部加「生成于 <时间戳>」,此后仅变化章节静默增量 |

## 2. CI 链修复(提交 24d2e3d / 6dc817f / 74ba466 / bc778bf)

此前 4 条 CI 全红,连锁三层根因逐一修复,现为 4/4 全绿:

1. **gradlew 权限位丢失**(根因):Windows 提交使 100755→100644,Linux runner `Permission denied`。git update-index --chmod=+x 修复
2. **core 文档一致性测试**(4 个):重写 README 后与「README 生成器 + docs/readme 13 语言译文体系」脱节。补 generated:knowledge/providers 标记段(gradlew updateReadme 生成);删除 docs/readme 译文存档,测试改为只校验存在的译文;排障表 logcat tag 去反引号
3. **androidTest 编译错误**:AboutScreenTest/SelfCheckScreenTest 引用旧签名(issueUrl/onGithub 等)未跟上「关于页重做+反馈改邮箱」。已对齐
4. **局域网明文 HTTP 误拦**(真回归):M2 审计加固的 LocalHosts.unencryptedRemote 误用严格判定 isLocal,把 `http://nas:8000` 这类不带点局域网机器名当公网拦截。改用 bypassesProxy 同一判定(.local/.lan/.home.arpa/.internal/不带点机器名/100.64/10 组网段放行);ModelSetupViewModelTest 断言对齐新拦截行为

## 3. 独立版定位(提交 bf4d2cd 等)

- README 中英双语重写:**去上游化**——删上游徽章/NOTE 上游链接/「相对上游的主要改动」章节(改为「核心特性」)/License 章节上游致谢行,零上游提及(grep 核验)
- 「方式 B」下载改为本仓库 Releases
- GitHub 描述更新为独立双语版,homepage 指向 Releases
- LOGO 替换:docs/media/logo.png 用项目新 logo 覆盖 + README 引用加 `?v=2` cache-buster(GitHub raw CDN 缓存)
- 保留 LICENSE/NOTICE 的 Apache-2.0 上游署名(合规要求,与门面定位无关)

## 4. 更新链路恢复(提交 61b1d6b)

此前 fork 摘除了更新渠道;本阶段从 git 历史找回并接回,指向 liuda1999/PainMod:
- `MikaLinks` 更新 API/发布页、`DownloadUrls` 双基底(**更新 APK→本仓库;语音包→保留上游**,voice-models 附件仍在上游)
- MainActivity 恢复启动自动检查/WiFi 后台下载/关于页接线;AboutScreen 恢复检查更新组卡
- 测试对齐:官方基底换新仓库 + 「上游地址不再是 APK 官方源」拒绝用例

## 5. 交付前验收(2026-12-15,全部通过)

- **MCP 功能完整性**:core 的 mcp 包服务端(RPC/USB/mika_* 工具集)、设置接线、三重 Keystore 加密(token/servers/relay)、生命周期 ensureRunning、Go 的 relay 配对链路、单测+androidTest 覆盖
- **敏感信息扫描**:五类模式扫 5286 跟踪文件,零真实密钥(命中全为测试假数据/字段名/文档示例)
- **测试**:CI 全量(app+core+relay+cli 全部测试)全绿;本地 3 个 sandbox 失败为 Windows 符号链接特权(环境限制,CI Linux 绿)
- **实机**:小米回归安装/启动/零崩溃;APK 180.6MB 打包并同步 Release

## 6. 发布记录

| 版本 | 内容 | 产物 |
|---|---|---|
| v0.0.1 | 独立版首发(防自录三级守卫/仪表盘/体检/更新链路) | [Release](https://github.com/liuda1999/PainMod/releases/tag/v0.0.1) |
| v0.0.2 | 荣耀实机四问题修复 + CI 全绿基线 | [Release](https://github.com/liuda1999/PainMod/releases/tag/v0.0.2),PainMod-v0.0.2.apk 166.5MB |

## 7. 遗留与风险

- **荣耀实机自动化回归未做**:荣耀手机未连 adb,四问题修复基于代码分析+小米回归;建议连 USB 调试后跑 logcat 复核
- **通知栏小图标**:ic_notification.xml 仍是上游旧标剪影,需单色矢量新版(位图不能直接用)
- **Windows sandbox 三件套**:symlink 特权导致本地单测 3 个失败,CI 无碍;如需本地全绿可开启 Windows 开发者模式
- **Social preview 分享卡**:需在 GitHub Settings 手动上传新 logo(API 不可设)
- **GitHub token**:已在对话文本中暴露过,建议轮换后同步更新 remote URL
