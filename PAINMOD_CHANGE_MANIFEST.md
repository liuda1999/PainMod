# PainMod 改名变更文件清单（正式交付物）

> 本清单为「PainMod / 痛苦模组」改名的正式变更文件清单交付物，替代过程性代用文件 `baseline-diff-final.txt`。
> 基线：`.git.painmod-backup-20261210T074859Z`（原 .git，13 个上游提交）的 HEAD 树 vs 当前工作区，逐文件 SHA-256 对比。
> 复现命令（PowerShell 5）：对基线执行 `git --git-dir=<备份路径> archive HEAD --output=<tmp>.tar` 后 `tar -xf` 解包，再对两边全量 `Get-FileHash -Algorithm SHA256` 逐相对路径比对（排除 `.git`、`.git.painmod-backup-*`、`build`、`.gradle`、`.kotlin`、`.idea`、`node_modules`、`dist`、`reference`、`local.properties`）。

## 一、总览

| 类别 | 数量 | 备注 |
|---|---|---|
| 修改 | 1655（基线口径）| 见第三节分组 |
| 新增 | 1 | PAINMOD_LOGO_REPLACEMENT_CHECKLIST.md |
| 删除 | 0 | 无 |
| 重命名 | 0 | 无（本次改名约定不改任何文件名）|
| 复核增量批次 R1/R2（本清单生成前） | 51 | 13 mcp URL + 34 fa 波斯语 + 1 aidl + 1 tools/sandbox + 1 eval + 1 ISSUE_TEMPLATE + 2 tools/mcp + 1 日志 TAG（详见第四节）|

## 二、与 baseline-diff-final.txt 的交叉校验

| 校验项 | 结果 |
|---|---|
| baseline-diff-final.txt 头部统计 | `BASELINE DIFF: changed=1655 added=1 removed=0` |
| 新增标记 | `+ PAINMOD_LOGO_REPLACEMENT_CHECKLIST.md`（唯一）|
| 删除标记 | REMOVED 段为空 |
| 重命名标记 | 脚本按"删除+新增"成对检测，实测无成对项 → 0 重命名 |
| 覆盖范围 | git ls-files 全量（5338 文件）+ 备份树全量，双向比对 |

## 三、基线 1655 修改文件分组

| 组 | 数量 | 代表内容 |
|---|---|---|
| app/src/main/res（显示文案） | ~755 | strings*.xml 全语言显示值（英文 PainMod、简体 痛苦模组、繁体 痛苦模組）、themes 保留 Theme.Mika |
| app/src（kt/java/aidl） | ~444 | 显示字符串/注释/测试断言对齐；Manifest 组件名、Theme.Mika、工具名 mika_* 等高风险项未动 |
| core/src（prompts/快照/测试） | ~321 | prompts 显示文案、prompt-surface/loop-snapshots 金样重生成、测试断言 |
| docs | 94 | README 及 12 语言译文、docs/**（构件引用保留实名）、design/plans、specs |
| 根 | 3 | README.md、settings.gradle.kts（rootProject.name="PainMod"）、.gitignore |
| 其他 | ~36 | .github 模板/workflow 文案、tools、eval 等（部分仅增/删行）|

校验命令输出留档：`E:\工作台\.trae\tmp-logs\baseline-diff-final.txt`（1655 全量逐文件清单）。

## 四-B、人工确认决策批次 R3/R4（2026-12-11，用户逐项决策后执行）

| 决策项 | 用户决策 | 执行内容 | 验证 |
|---|---|---|---|
| P-011 CI 命名 | 全部改 PainMod | `mika-test-apk.yml`→`painmod-test-apk.yml`（git mv）；2 个 workflow 文件内显示名/artifact 名 `\bMika\b`→PainMod（8 处） | 文件重命名 ✓；内容 residual=0 |
| P-012 原型 | 改为 PainMod | `docs/design/prototypes` **16 个 HTML 全部**处理：独立词 Mika→PainMod 共 154 处（首批 2 文件 51 + 补齐 11 文件 103）；原型内 7 处小写模拟 URL 保持原样 | 码位法残留=0 |
| P-013 CLI 包文案 | 改文案、坐标不动 | companions/mika 内 10 文件 100 处独立 Mika→PainMod（pyproject description/SKILL.md/py/HTML/JS/测试）；`mika-phone-cli`/`mika` 命令/`SKILL name: mika`/`mika_cli.py` 等坐标未动 | residual=0 |
| 附加 README URL 行散文 | 散文改 PainMod、URL 保留 | README.md + 12 译文：URL 行内散文 Mika→PainMod（~300 处）；`wangzan101/Mika` URL 保护还原（README 19 + 译文 19/18 处） | 保护串残留=0；`github.com/wangzan101/Mika` 全仓=251（225+26 与基线口径一致）；URL 误改（wangzan101/PainMod）=0 |
| README 指纹联动 | （随散文变更） | README 指纹更新为 `0f3e7a6c0e46`；12 译文 translated-from 标记同步 | 待 repoTest（ReadmeTranslationsTest）确认 |

> 执行备注：R3 首轮存在占位符还原未执行的缺陷（UPSTREAMURLKEEP ×247 残留，README+12 译文），已单独还原并终验清零；R3 首轮仅覆盖 16 个原型中的 2 个，已补齐其余 11 个含命中文件。


## 四、复核增量批次（audit-remediation R1/R2，2026-12-11）

| 文件 | 修改内容 | 验证 |
|---|---|---|
| `app/src/main/res/values{,-ar,-es,-fa,-in,-ja,-ko,-pt,-ru,-tr,-vi}/strings_mcp.xml` | 22 处 `wangzan101/PainMod` URL → `wangzan101/Mika`（与 MikaLinks.REPO 一致） | git diff 实锤 + grep 清零（wangzan101/PainMod=0）|
| `app/src/main/res/values-zh/strings_mcp.xml`、`values-b+zh+Hant/strings_mcp.xml` | 4 处 `wangzan101/痛苦模组(組)` URL → `wangzan101/Mika` | git diff 实锤（正文 痛苦模组 CLI 保留）|
| `app/src/main/res/values-fa/*.xml`（34 文件） | 260 行波斯语旧名 میکا → PainMod | git diff 实锤；8 字节精确搜索残留=0 |
| `app/src/main/aidl/com/wangzan101/mika/shell/IMikaShell.aidl` | 注释独立词 Mika → PainMod ×30；接口名 IMikaShell 未动 | git diff 实锤 |
| `tools/sandbox/README.md` | 散文 Mika → PainMod ×5；libmikarun.so/mikarun.c/产物名保留 | git diff 实锤 |
| `eval/README.md` | 标题与正文 Mika → PainMod ×2；命令中包名 com.wangzan101.mika 保留 | git diff 实锤 |
| `.github/ISSUE_TEMPLATE/device-report.yml` | 双语显示文案 Mika → PainMod ×5 | git diff 实锤 |
| `tools/mcp/build_logos.py`、`tools/mcp/check_catalog.py` | UA/clientInfo `mika-build-logos`/`mika-catalog-check` → `painmod-*` ×5；版权行 Mika authors 保留 | git diff 实锤 |
| `app/src/main/java/com/wangzan101/mika/channel/ChannelKeepAliveService.kt` | 日志 TAG `"MikaChannelService"` → `"PainModChannelService"` | git diff 实锤 |

## 五、明确未修改项（高风险保留，完整清单见 PAINMOD_RETAINED_IDENTIFIERS.md）

包名/namespace `com.wangzan101.mika`、applicationId `com.tongkumozu.app`、类名 Mika* 全系、AIDL 接口名 `IMikaShell`、资源 key（`Theme.Mika`、`miniapp_ui_by_mika`、`tool_mika_*`）、自身工具名 `mika_*`/`ask_mika`/`mika-ask`、沙箱协议变量 `MIKA_*`、签名 `app/signing/mika.lineage` 与 gradle 签名属性、native 库 `libmikarun.so`、发布产物名 `mika-<版本>-*.tar.gz`、上游 URL `github.com/wangzan101/Mika`、`companions/mika` 与 `companions/mika-feishu` 全部构件、plugins 插件 ID、唤醒词常量 `"你好米卡"`、全部 Logo 图片（53 张哈希与基线一致）。
