# 亮度管理 / Brightness Manager

> Android 自动亮度曲线管理器 · LSPosed 模块 · 需 Root
> Auto-brightness curve manager for Android · LSPosed module · Requires Root

[中文说明](#中文) · [English](#english)

---

## 中文

### 这是什么

系统自动亮度不对你的眼——要么偏暗，要么刚开灯就刺眼。本模块把“环境光 → 亮度”这条曲线交回你手里：在手机上画一条你自己想要的曲线，系统就按它给亮度。

### 核心特性

- **可视化曲线编辑**：横轴环境光（对数刻度），纵轴亮度档位 0-255
- **基准线**：偏移模式同时画出“偏移度数”与“原生亮度”，一眼看出加了多少
- **两种模式**：曲线模式（直接指定亮度）与偏移模式（在系统原生值上加减）
- **真实曲线插值**：与 AOSP `MonotoneCubicSpline` 同源的 PCHIP 算法，不会鼓包过冲
- **四条参照线**：设定曲线（蓝）、已保存曲线（紫）、系统原生曲线（灰）、当前亮度（黄）
- **拖点体验**：直接拖整条平移，长按 1 秒切单点微调（震动提示）
- **撤销 / 重做**：最多 30 步历史
- **采样记录**：后台前台服务记录“环境光 + 实际亮度”，图表底部显示光照分布热力条
- **横轴自适应**：自动聚焦你实际用到的光照范围，也可在设置中切三档
- **草稿机制**：改动自动存草稿，关 App 不丢；点「保存应用」才真正生效
- **快照与回滚**：首次启动保存系统原始曲线，长按「重置」5 秒恢复

### 安装要求

| 项 | 要求 |
|---|---|
| Android | 9+（本机验证：Android 14 / SDK 34） |
| Root | **必需**（Magisk / KernelSU） |
| LSPosed | **必需**，模块需在作用域中勾选“系统框架” |

### 安装步骤

1. 安装 APK
2. 打开 LSPosed 管理器 → 模块 → 启用「亮度管理」
3. 模块作用域勾选 **系统框架（android）**
4. 重启手机
5. 打开 App，右上角「设置」确认 Root / LSPosed 均为绿色

### 使用方法

| 操作 | 效果 |
|---|---|
| 直接拖点 | 整条曲线同步平移 |
| 长按点 1 秒 | 只调这一个点（震动） |
| 双击空白 | 加点 |
| 长按「重置」5 秒 | 恢复系统原始曲线 |
| 双指捏合 | 缩放熄灭/放大横轴量程 |
| 双指左右拖 | 平移横轴范围 |
| 底部滑块 | 拖动两端手柄直接改量程 |
| 设置 → 量程 | 切换 自动 / 全量程 |
| 设置 → 刻度 | 切换 对数压缩 / 对数等宽 / 线性均分 |
| 设置 → 采样 | 后台采样 / 光照分布 / 清空数据 |
| 「保存应用」 | 写入系统，立即生效 |

### 自动化规则（9.10+）

主界面第二排「自动」进入。规则 = 触发条件 + 执行动作：

- **条件**：时间段、星期、前台应用、环境光范围、亮度范围、充电状态、横竖屏
- **动作**：切换方案槽、固定亮度、叠加偏移、限定上下限、曲线/偏移模式切换、暂停模块干预
- 多条规则按「优先级」数字大的先命中；命中集合变化即时生效
- 支持「导出 / 导入」备份到 Download 目录

英文说明见下方 English 节。

### 机型支持

本仓库 `config/devices/` 下每个 JSON 是一个已收录机型，内含该系统原生曲线、传感器量程与调优建议。
App 打开时会按 `Build.MODEL` 自动比对，在设置页显示“已收录 / 未收录”。

- 已收录：`NX769J`（红魔 9 Pro / RedMagic 9 Pro）
- 提交新机型：复制 `_template.json`，填入你的机型曲线

### 配置中英双语

每个机型 JSON 中的 `notes_zh` / `notes_en` 为双语说明，`name_zh` / `name_en` 为双语机型名。

---

## English

### What it is

Stock auto-brightness rarely matches your eyes — too dim indoors, blinding right after you turn on a light. This module hands the `ambient lux -> screen brightness` curve back to you: draw the curve you want on your phone, and the system follows it.

### Features

- **Visual curve editor**: X = ambient lux (log scale), Y = brightness level 0-255
- **Two modes**: Absolute (specify brightness directly) and Delta (offset from system value)
- **Real spline interpolation**: PCHIP, same family as AOSP `MonotoneCubicSpline`, no overshoot
- **Stock reference line**: white line = stock curve, blue line = your target
- **Drag behavior**: drag moves the whole curve; hold 1s to edit a single point (haptic feedback)
- **Undo / Redo**: up to 30 steps
- **Sampling**: foreground service records `lux + actual brightness`, shown as a density heat bar
- **Adaptive X axis**: focuses on the range you actually use; three presets available
- **Draft system**: edits auto-saved as draft, survive app restart; only "Save & Apply" takes effect
- **Snapshot & rollback**: system curve snapshotted on first launch; long-press "Reset" 5s to restore

### Requirements

| Item | Requirement |
|---|---|
| Android | 9+ (verified on Android 14 / SDK 34) |
| Root | **Required** (Magisk / KernelSU) |
| LSPosed | **Required**, must enable scope for System Framework |

### Install

1. Install the APK
2. Open LSPosed Manager -> Modules -> enable "Brightness Manager"
3. Enable scope: **System Framework (android)**
4. Reboot
5. Open the app, tap "Settings" and confirm Root / LSPosed are green

### Device support

Each JSON under `config/devices/` describes one supported device: stock curve, sensor max range, and tuning notes. On launch the app compares `Build.MODEL` and shows supported status in Settings.

- Supported: `NX769J` (RedMagic 9 Pro)
- To add yours: copy `_template.json` and fill in your device curve

### Bilingual config

Each device JSON carries `notes_zh` / `notes_en` and `name_zh` / `name_en`.

### Automation rules (9.10+)

Tap "Auto" on the main screen. A rule = trigger conditions + actions:

- **Conditions**: time range, weekday, foreground app, lux range, brightness range, charging, orientation
- **Actions**: switch profile slot, fix brightness, apply offset, clamp range, curve/delta mode, pause module
- Higher "priority" number wins; effective immediately when the matched set changes
- Export / import rules as `.conf` files in Download

---

## License

MIT
