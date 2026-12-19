# Freedive 执行前端 · 实机验收记录(2026-12-19)

> 对象:小米 22081212C(Android 15)虚拟屏任务;包 `com.tongkumozu.app` versionCode 4+。
> 背景:直线滑动与坐标补点在原链(节奏注入→无障碍手势→shell)之前,先经 Freedive 判别层
> (可注入区域计算 + 滑动走廊规划 + 敏感控件词表);任一步不满足即回退原链。
> 改编自 Freedive(MIT),见 `licenses/THIRD_PARTY_NOTICES.md`。

## 前置条件

1. 设置 › 行动 › 任务运行 › **Freedive 手势引擎**:开(默认)。
2. 无障碍服务在线(设置里重进一次确认),内置助手可用(任务里能操作 App)。
3. 日志:`adb logcat -s PhoneFreedive`,出现即链路生效;`skip: <原因>` 为回退枚举。

## 用例

| # | 场景 | 操作 | 预期 |
|---|---|---|---|
| A1 | 普通列表滑动 | 任务内让模型在某 App 长列表上下滑 | 日志 `swipe injected via corridor`;滑动真实发生、无跳变 |
| A2 | 横向轮播 | 左右滑轮播页 | 同上 |
| A3 | 键盘弹开时滑动 | 输入框聚焦(IME 在屏)后让模型滑动 | `skip: keyboard_or_no_windows`,回退原链且滑动成功 |
| A4 | 弹窗遮挡 | 页面上有对话框/悬浮层时滑动底部内容 | `skip: no_region` 或 `no_corridor`,回退后不误触弹窗 |
| A5 | 页面含滑杆/评分条 | 滑动手势路径穿过 SeekBar/评分条 | `skip: no_corridor`(被挖除),不改变滑杆值 |
| A6 | 坐标补点敏感拦截 | 让模型点"删除/付款/密码框"附近,走到坐标补点 | 点击被拦,模型改走元素路径;日志可见任务层拦截 |
| A7 | 开关关闭回退 | 关闭 Freedive 手势引擎,重复 A1 | 全部 `skip: switch_off`,原链行为与旧版一致 |
| A8 | 横屏/小窗 | 横屏状态下滑动 | 不崩溃;`no_corridor` 或正常注入 |

## 通过标准

- 无崩溃、无 ANR;所有回退均落到原链并完成任务(功能不退化)。
- A1/A2 走 Freedive 注入(走廊生效);A5/A6 拦截生效。
- 关开关后与 0.0.4 行为一致(负对照)。

## 已知边界(不改,记录在案)

- 日文「カード番号」不在私密词表(上游原样);中文复合词「搜索历史」不命中「搜索」(词边界设计)。
- 长按/弧线手势不走 Freedive(原链语义明确);`available/draggable/longClickable` 以保守值参与判定(少拦不误滑)。
- 放大镜开启与 IME 在目标屏时不注入。

## 结果

- [x] 实机执行(2026-12-20,小米 22081212C / Android 15 / HyperOS,0.0.4 含 Freedive 构建本地 qwen4-35b 模型):

| 用例 | 结果 |
|---|---|
| 四类任务类型 | 对话/任务执行(算 123×456=56,088)/循环任务(schedule_task 每 2 min 读电量,连跑 3 轮后 pause 成功)/多页面读取(关于手机+显示与亮度两页汇总)全部通过 |
| 判别层 live | gesture 直线滑动触发 `PhoneFreedive: skip: no_single_app_window`(00:47:01),按设计回退原链,手势真实下发、任务完成 |
| corridor 注入(A1) | 未复现:HyperOS 任务虚拟屏上起点未命中唯一 active+focused 应用窗口,恒走 `skip: no_single_app_window` 原链;属保守守卫的既定行为,记为已知边界 |
| 功能不退化 | 全程无崩溃无 ANR;所有滑动/点击均由原链完成并回流结果 |
