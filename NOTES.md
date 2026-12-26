# 项目笔记：brightness-manager（自动亮度曲线管理）

> 每完成一个阶段就更新；只记有用的信息，不记流水账。

## 目标

- Android 自动亮度曲线管理（LSPosed 模块），自维护版本。仓库 "GLTCS/brightness-manager"。

## 当前状态

- 2026-12-19：9.10 发布完成。已提代码到 GitHub `c274985d`，打了 tag `v9.10` 和 Release（附 APK 217,957 B，md5 867356ec…），`config/latest.json` 指向 9.10/versionCode 100；本机已安装 9.10 并同步了 LSPosed 库的 apk_path（需重启 framework 才加载新 hook）。
- 2026-12-26（新会话接管入口）：本机在跑 **9.13（v127，md5 938d29da…）**，hook 已实际运行；远端 main `77087b8edc`；最新 Release 仍 v9.12u。**完整现状/设计/坑/待办见 `会话梳理_20261226.md`（一页总览）**。
- 2026-12-26：**已结转新会话「自动亮度APP」**（session-f0d93b4f-3df7-4146-ab7d-462785fd6b30，DSH Go 新建，标题已重命名；首条消息指向 `会话梳理_20261226.md` 与 NOTES）。新会话 cwd 默认 `/root/workspace`（新对话未继承项目工作区），内容里给了绝对路径。

## 关键决定

- 2026-12-17：本地目录归位进 DSHwork 并建档。
- 2026-12-19：构建改用本机工具链（javac shim → /usr/bin/dalvik-exchange → aapt2 link → zip 注入 classes.dex/assets/xposed_init → apksigner，密钥 backup/9.9/lspfix.jks 口令 lspfix123）。manifest 必须同步到 /sdcard/Download/lspfix/stage5/AndroidManifest.xml（aapt2 link 用那份）。
- 2026-12-19：github.com:443 的 git push 超时，但 api.github.com 通；改用 Git Data API 推（/tmp/gh_push.py 逻辑），树比对一致。

## 待办

- [x] 2026-12-20：9.10 hook 重启后验证通过（stage=alive / syscurve=real）；时间段规则真机链路验证通过（auto changed rules=1，亮度生效 120）。
- [x] 2026-12-20：9.11b 验证通过（versionCode 101，md5 25a08c9c）。B1 亮度条件命中→加工 120→下发生效；B2 回退路径不再 NaN。真机链路全通。
- [ ] 已知设计性抖动：「亮度区间条件」+「固定亮度动作」组合会自激振荡（条件以改后的亮度为输入）。后续可在引擎里加 2 秒保持或把条件输入锁定为规则生效前的值。
- [x] 2026-12-20 9.12：多机适配完成。C1=配置文件 chown system:system（App 写入自动修属主）+ hook 切方案后回写 brightness.conf（切方案持久化，重启不丢，真机验证「切方案 slot=2 回写=true」）。C2=DeviceProfile 本机档案（传感器量程/原厂曲线/机型自采，拒绝采集退出；社区库只补 notes，本机读不到曲线时偏移功能报错关闭）；设置页档案卡（查看/复制/上报 Issue/AI 指导复制）。加固=hook 候选类名列表扩 4 个+未命中 dump 实存类名。真机验证：fixed 全链路（加工 138.8→150 下发生效）+ slot 切方案全链路 + 持久化。APK md5 acc9c81b v104。
- [x] 2026-12-20 9.12d（v105，md5 1ef70201）：修 App 启动即崩——lambda 在 dx 1.16 下无脱糖（NoSuchMethodError LambdaMetafactory），9 处 lambda 全改匿名内部类，dex 验证 metafactory=0，App 正常启动、无新 crash。**打包铁律：编译后 dex 必须 grep metafactory 确认为 0**。
- [x] 2026-12-20 9.12f（v107，md5 6975e740）：修「方案管理」启动自动弹出——refreshProfileDialog 在窗未开时会 showProfiles()（9.1 遗留副作用），prefetchSlots 回调一触发就拉窗。已改为窗未开时直接 return。另 9.12e：采集弹窗只问一次（profile_asked 标记）、拒绝不退出、设置页可手动补采。
- [x] 2026-12-20 9.12h~j：十字改成贴预期亮度线；新增暗金虚线「当前曲线」（brightness.conf 生效配置全程轨迹，App 载入时采样喂 setCurrentCurve）；「当前亮度」= 纯文字无数字、带引线钉在暗金线上（锚点 lux=图横向 0.72，曲线变才跟着重算），与预期亮度标签避让；删掉旧的当前亮度横虚线。教训：用户说「像预期亮度那样」= 要引线式标签且不要数字（预期亮度未选中点时也不带数字）。
- [x] 2026-12-20 9.12k：模式按钮改四模式（单击循环 曲线→偏移→自动→学习，长按1秒弹菜单）；删第二排「自动」按钮；学习模式隐藏图表区（先留空）；曲线模式不画暗金「当前曲线」及标签；修 undo/redo/回到打开时/长按完全重置 四处缺 preview() 导致亮度不跟；setBoardOnly(false) 补解锁。
- [x] 2026-12-21 9.12l（v113）：学习模式 v1——hook 侧 /data/system/brightness_learn.conf 开关；手动调亮度→等 4 秒稳定→记 (ts,lux,保存曲线值,用户值) 到 brightness_learn.csv；输出=保存曲线+按 lux 邻近距离/时间衰减加权偏移；学习模式独立不控其他模式，图表只读（灰虚线保存曲线/蓝线学习曲线/橙点记录）；模式按钮长按 1 秒带变色+震动+倒数反馈；自动规则无启用规则时不采集不评估。**hook 新 dex 需重启 system_server 生效，用户要求不重启，等用户自己弄**。
- [x] 2026-12-21 9.12m（v114，md5 6eca8e9a）：修「系统滑块调亮度被覆盖」——自动亮度下系统滑块写的是 screen_auto_brightness_adj，hook 每轮 readAdj 并 applyAdj01 叠加到输出（adj>0 变亮、<0 变暗），adj 变化时 watcher 触发重算；学习模式改为以 adj 变化为手动信号（screen_brightness 是结果不可靠），拖动中即时预览（learnPreview255，模型值叠加 adj 输出），稳定 4 秒后记样本并清预览转成学习偏移；App 进程消失约 15 秒自动关学习模式（防 App 被杀卡死）。
- [x] 2026-12-21 9.12n（v115，md5 bc057c1e）：学习模式新 UI（LearnView）——横轴时间 0~24h、纵轴 lux（对数）、点色=用户调到的亮度（紫暗→黄亮）、两条按小时二聚类的平均 lux 线（暗簇青/亮簇橙）、当前时刻竖线；学习模式隐藏编辑按钮（加点/删点/编辑点/方案/保存/重置），新增「初始化」「暂停学习」按钮（初始化清空 learn.csv+重读样本；暂停写 paused=1 保持输出停采样）；adj 增益封顶 35%（满格不再顶到 255，修「点一下自动亮度最大」）；已清 3 条脏样本（tgt=255）并把 adj 复位 0。
- [x] 2026-12-21 9.12o/p（v117，md5 79c08339）：修「系统亮度条点完又自动弹回」——根因：学习模式里我们仍用自己的模型输出覆盖系统（每 1.4 秒写一次 mScreenAutoBrightness），把系统的 adj 结果盖掉；且目标公式把已学偏移也算了进去导致漂移。改为：**学习模式完全不控亮度**（只读记录，系统原生自动亮度跑），adj 稳定 4 秒后记 (ts,lux,保存曲线,系统当前亮度) 样本；保存曲线值 clamp 0~255；样本时间戳统一秒。普通模式继续 applyAdj01(增益 0.35) 叠加系统滑块。
- [x] 2026-12-21 9.12q（v118，md5 478458d6）：学习模式只在系统自动亮度开启（screen_brightness_mode=1）时生效；自动亮度关掉（mode=0）时 learnTick 直接返回，不记样本不干预（用户明确：只关心自动亮度开启时拖亮度条的情况）。
- [x] 2026-12-22 9.12r（v119，md5 69a15acb）：修「其他模式点不动编辑点」——自动模式的 ScrollView 离开时只隐藏了内层 autoPanel，透明的 ScrollView 还盖在图表上吃掉所有触摸；改为保存 autoScroll 引用、整层隐藏/显示。修「学习模式无散点」——删掉「App 进程消失 15 秒自动关学习」（用户切出去拖亮度条正是要记录的时刻，App 被回收不该停学）；另给 lux 平均线加 60 秒缓存（不再每 2.5 秒读 6.6MB samples.csv）。副屏实测：模式循环、拖点、学习图两条平均线均正常。
- [x] 2026-12-22 9.12s（v120，md5 9ebd84a2）：修「拖完亮度条被 hook 每秒拉回」——watcher 每秒 force set 与系统 adj 叠加互相打架形成振荡（dbg：mScreenAuto 0.52→0.63→0.76→0.05 反复）。加防振荡冷却：force set 后 2 秒内 lux/adj 均未变则跳过覆盖；用户拖滑块（adj 变）或环境光变仍即时生效。用户重启 system_server 后生效，待验证。
- [x] 2026-12-22 9.12t（v121，md5 fa2ef8c5）：主模式持久化——setMainMode 时写 Preferences("main_mode")，进界面（首次 onResume，加 modeRestored 标志防重复恢复）时读回并 setMainMode(saved)。采样现状回答：App 内曲线实时显示用 SENSOR_DELAY_NORMAL（界面级），samples.csv 落盘由 SampleService 用 SENSOR_DELAY_UI + 去抖（lux 变化<±3% 且亮度没变不记，最小间隔 400ms，实际记录多为事件驱动而非固定周期）；学习模式不用拉长采样周期——学习样本走 hook 侧 learnTick（adj 稳定 4s + 8s 限频），与 samples.csv 无关；默认"跟随软件"合理，不必改。
- [x] 2026-12-22 9.12u（v122，md5 e7074843）：纯重构——showSettings（原 460 行）拆成 settingsTabCommon/Api/Sample/About 四个方法（每个 Tab 一个，section 归属核对过：常用=设备+运行状态、接口=外部接口+数据文件、采样=量程+刻度+后台采样、说明=界面+更新+关于+操作说明+曲线）；删死字段 autoListHost。行为零变化。剩余技术债：跨文件重名小工具（clamp/dp/fmt/runRoot 等 16 处）未抽 Utils，改动面大收益低，暂不做。
- [x] 2026-12-22 GitHub Release v9.12u 已发（release id 492542710），APK 资产 BrightnessManager-9.12u.apk（md5 e7074843，242581 字节）已上传；remote main=e7d7bc907e 与本地一致。待办清零。 + latest.json；多机型 JSON 收录扩充；备份更新（留最新两份）。

- [x] 2026-12-23 9.13（v127，md5 938d29da）：**学习模式 v2 重做**（按 23 题 + 5 题问卷定稿）：
  · hook：学习模式从「只观察」改「自主动态学习 + 完全替代控亮度」——afterHookedMethod 直接 setResult 学习值、watcher 变化时 force set；拖动中 4 秒不接管、拖完满 4 秒接管；每秒仅 lux±5% 或分钟变了才重算；学习期间自动规则 tick/切方案全冻结。
  · 模型：w = K_lux(硬截断 ±0.5 十进位，高斯 σ0.5) × K_时刻(24h 环形 σ1.5h) × K_星期(7 天环形 σ1d) × K_新旧(半衰期14天) × K_app(同App×1.3) × K_类型(满意×0.5)。两条路线 = 每小时暗/亮 lux 锚线（App 从 samples.csv 算、写 /data/system/brightness_learn_route.conf），样本/查询按离哪条锚近归类，两条并行、各算各的。总权重<1 → 首启快照曲线（App 导出 /data/system/brightness_snapshot.conf）；否则输出=Σw·tgt/Σw。
  · 记录：csv 新格式 ts,lux,拖前亮度,拖后亮度,app,kind(m/s)，旧 4/5 列兼容；30 天/500 条；手动样本稳定 4s 记、8s 限一条，拖前亮度取上一轮快照；新增满意样本（30 分钟无拖动记一条，×0.5）；亮屏 + 自动亮度开才记。
  · 界面：旧「时间×lux 散点 + 两条平均 lux 线」去掉，换成 v2 面板——推算亮度 vs 原机曲线（首启快照）、权重/回退提示、命中样本高亮列表（读 /data/system/brightness_learn_state.txt）；删「生成曲线」按钮；标题标签改「学习模式 执行中 / 学习暂停 保持输出」。
  · 验证：离线按真实样本+锚线复算（当前样本权重多 <1 → 正常回退快照）；App 用临时状态文件预览新面板（命中 4 条 / 回退提示）后已删；快照、锚线两文件已由 App 正常写出。**hook 新 dex 需重启 system_server 生效（等用户自己重启）**。
- [x] 2026-12-20 9.12：多机适配完成。C1=配置文件 chown system:system（App 写入自动修属主）+ hook 切方案后回写 brightness.conf（切方案持久化，重启不丢，真机验证「切方案 slot=2 回写=true」）。C2=DeviceProfile 本机档案（传感器量程/原厂曲线/机型自采，拒绝采集退出；社区库只补 notes，本机读不到曲线时偏移功能报错关闭）；设置页档案卡（查看/复制/上报 Issue/AI 指导复制）。加固=hook 候选类名列表扩 4 个+未命中 dump 实存类名。真机验证：fixed 全链路（加工 138.8→150 下发生效）+ slot 切方案全链路 + 持久化。APK md5 acc9c81b v104。
- [x] 2026-12-20 9.12d（v105，md5 1ef70201）：修 App 启动即崩——lambda 在 dx 1.16 下无脱糖（NoSuchMethodError LambdaMetafactory），9 处 lambda 全改匿名内部类，dex 验证 metafactory=0，App 正常启动、无新 crash。**打包铁律：编译后 dex 必须 grep metafactory 确认为 0**。
- [x] 2026-12-20 9.12f（v107，md5 6975e740）：修「方案管理」启动自动弹出——refreshProfileDialog 在窗未开时会 showProfiles()（9.1 遗留副作用），prefetchSlots 回调一触发就拉窗。已改为窗未开时直接 return。另 9.12e：采集弹窗只问一次（profile_asked 标记）、拒绝不退出、设置页可手动补采。
- [x] 2026-12-20 9.12h~j：十字改成贴预期亮度线；新增暗金虚线「当前曲线」（brightness.conf 生效配置全程轨迹，App 载入时采样喂 setCurrentCurve）；「当前亮度」= 纯文字无数字、带引线钉在暗金线上（锚点 lux=图横向 0.72，曲线变才跟着重算），与预期亮度标签避让；删掉旧的当前亮度横虚线。教训：用户说「像预期亮度那样」= 要引线式标签且不要数字（预期亮度未选中点时也不带数字）。
- [x] 2026-12-20 9.12k：模式按钮改四模式（单击循环 曲线→偏移→自动→学习，长按1秒弹菜单）；删第二排「自动」按钮；学习模式隐藏图表区（先留空）；曲线模式不画暗金「当前曲线」及标签；修 undo/redo/回到打开时/长按完全重置 四处缺 preview() 导致亮度不跟；setBoardOnly(false) 补解锁。
- [x] 2026-12-21 9.12l（v113）：学习模式 v1——hook 侧 /data/system/brightness_learn.conf 开关；手动调亮度→等 4 秒稳定→记 (ts,lux,保存曲线值,用户值) 到 brightness_learn.csv；输出=保存曲线+按 lux 邻近距离/时间衰减加权偏移；学习模式独立不控其他模式，图表只读（灰虚线保存曲线/蓝线学习曲线/橙点记录）；模式按钮长按 1 秒带变色+震动+倒数反馈；自动规则无启用规则时不采集不评估。**hook 新 dex 需重启 system_server 生效，用户要求不重启，等用户自己弄**。
- [x] 2026-12-21 9.12m（v114，md5 6eca8e9a）：修「系统滑块调亮度被覆盖」——自动亮度下系统滑块写的是 screen_auto_brightness_adj，hook 每轮 readAdj 并 applyAdj01 叠加到输出（adj>0 变亮、<0 变暗），adj 变化时 watcher 触发重算；学习模式改为以 adj 变化为手动信号（screen_brightness 是结果不可靠），拖动中即时预览（learnPreview255，模型值叠加 adj 输出），稳定 4 秒后记样本并清预览转成学习偏移；App 进程消失约 15 秒自动关学习模式（防 App 被杀卡死）。
- [x] 2026-12-21 9.12n（v115，md5 bc057c1e）：学习模式新 UI（LearnView）——横轴时间 0~24h、纵轴 lux（对数）、点色=用户调到的亮度（紫暗→黄亮）、两条按小时二聚类的平均 lux 线（暗簇青/亮簇橙）、当前时刻竖线；学习模式隐藏编辑按钮（加点/删点/编辑点/方案/保存/重置），新增「初始化」「暂停学习」按钮（初始化清空 learn.csv+重读样本；暂停写 paused=1 保持输出停采样）；adj 增益封顶 35%（满格不再顶到 255，修「点一下自动亮度最大」）；已清 3 条脏样本（tgt=255）并把 adj 复位 0。
- [x] 2026-12-21 9.12o/p（v117，md5 79c08339）：修「系统亮度条点完又自动弹回」——根因：学习模式里我们仍用自己的模型输出覆盖系统（每 1.4 秒写一次 mScreenAutoBrightness），把系统的 adj 结果盖掉；且目标公式把已学偏移也算了进去导致漂移。改为：**学习模式完全不控亮度**（只读记录，系统原生自动亮度跑），adj 稳定 4 秒后记 (ts,lux,保存曲线,系统当前亮度) 样本；保存曲线值 clamp 0~255；样本时间戳统一秒。普通模式继续 applyAdj01(增益 0.35) 叠加系统滑块。
- [x] 2026-12-21 9.12q（v118，md5 478458d6）：学习模式只在系统自动亮度开启（screen_brightness_mode=1）时生效；自动亮度关掉（mode=0）时 learnTick 直接返回，不记样本不干预（用户明确：只关心自动亮度开启时拖亮度条的情况）。
- [x] 2026-12-22 9.12r（v119，md5 69a15acb）：修「其他模式点不动编辑点」——自动模式的 ScrollView 离开时只隐藏了内层 autoPanel，透明的 ScrollView 还盖在图表上吃掉所有触摸；改为保存 autoScroll 引用、整层隐藏/显示。修「学习模式无散点」——删掉「App 进程消失 15 秒自动关学习」（用户切出去拖亮度条正是要记录的时刻，App 被回收不该停学）；另给 lux 平均线加 60 秒缓存（不再每 2.5 秒读 6.6MB samples.csv）。副屏实测：模式循环、拖点、学习图两条平均线均正常。
- [x] 2026-12-22 9.12s（v120，md5 9ebd84a2）：修「拖完亮度条被 hook 每秒拉回」——watcher 每秒 force set 与系统 adj 叠加互相打架形成振荡（dbg：mScreenAuto 0.52→0.63→0.76→0.05 反复）。加防振荡冷却：force set 后 2 秒内 lux/adj 均未变则跳过覆盖；用户拖滑块（adj 变）或环境光变仍即时生效。用户重启 system_server 后生效，待验证。
- [x] 2026-12-22 9.12t（v121，md5 fa2ef8c5）：主模式持久化——setMainMode 时写 Preferences("main_mode")，进界面（首次 onResume，加 modeRestored 标志防重复恢复）时读回并 setMainMode(saved)。采样现状回答：App 内曲线实时显示用 SENSOR_DELAY_NORMAL（界面级），samples.csv 落盘由 SampleService 用 SENSOR_DELAY_UI + 去抖（lux 变化<±3% 且亮度没变不记，最小间隔 400ms，实际记录多为事件驱动而非固定周期）；学习模式不用拉长采样周期——学习样本走 hook 侧 learnTick（adj 稳定 4s + 8s 限频），与 samples.csv 无关；默认"跟随软件"合理，不必改。
- [x] 2026-12-22 9.12u（v122，md5 e7074843）：纯重构——showSettings（原 460 行）拆成 settingsTabCommon/Api/Sample/About 四个方法（每个 Tab 一个，section 归属核对过：常用=设备+运行状态、接口=外部接口+数据文件、采样=量程+刻度+后台采样、说明=界面+更新+关于+操作说明+曲线）；删死字段 autoListHost。行为零变化。剩余技术债：跨文件重名小工具（clamp/dp/fmt/runRoot 等 16 处）未抽 Utils，改动面大收益低，暂不做。
- [x] 2026-12-22 GitHub Release v9.12u 已发（release id 492542710），APK 资产 BrightnessManager-9.12u.apk（md5 e7074843，242581 字节）已上传；remote main=e7d7bc907e 与本地一致。待办清零。 + latest.json；多机型 JSON 收录扩充；备份更新（留最新两份）。

## 关键决定（续）

- 2026-12-20：dbg() append 模式在部分 system_server 会话下静默丢行（原因未完全定位），改为「读全文+覆写+200KB 截断」，失败时 dbgFail 把异常写进心跳文件。**重要教训：调试 hook 时别只盯 dbg，先对照心跳 mtime 与 writeHit 是否更新再判定 hook 死活**；brightness>规则上限时规则静默不命中是正常行为（bright 条件），别误判成 hook 挂了。
- 2026-12-20：切方案语义升级——slot 动作命中时 hook 直接把槽内容**回写 brightness.conf**（C1 属主修复后可行），规则退出后方案保持（持久化语义）。与旧语义（退出即还原）不同，NOTES 里明示。

## 关键决定（续）

- 2026-12-20：aapt2 link **必须带 --auto-add-overlay**，否则 manifest meta-data 的 value 全部丢失 → LSPosed 静默不加载（xposedmodule=false）。排查了三小时，最后用 aapt2 dump xmltree 对比 9.10 发现。
- 2026-12-20：直接覆盖 LSPosed modules_config.db 会造成 lspd 持有已删除的 wal 句柄（(deleted)），缓存旧 apk_path → 注入静默失败。正确顺序：写回 db → killall lspd → nohup sh daemon 拉起 → killall system_server。killall lspd 后它**不会自愈**，必须手动 sh /data/adb/modules/zygisk_lsposed/daemon。
- 2026-12-20：currentBrightness 在 system_server 里没有 ContentResolver，反射 ActivityThread.currentActivityThread().getSystemContext().getContentResolver() 读 settings 表最可靠；mDisplayPowerRequest.screenBrightness 只作兜底。
- 2026-12-20：暗环境（lux<5）系统会置 mAmbientLuxValid=false 且 mScreenAutoBrightness=NaN；规则回退时若不强写会全黑。条件改为 lux>=0 即接管。

## 踩坑记录

- 踩坑一律记入错误记录（/sdcard/Download/AiWork/错误记录/，卡名带项目前缀），此处只留指针。
