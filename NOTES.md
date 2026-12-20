# 项目笔记：brightness-manager（自动亮度曲线管理）

> 每完成一个阶段就更新；只记有用的信息，不记流水账。

## 目标

- Android 自动亮度曲线管理（LSPosed 模块），自维护版本。仓库 "GLTCS/brightness-manager"。

## 当前状态

- 2026-12-19：9.10 发布完成。已提代码到 GitHub `c274985d`，打了 tag `v9.10` 和 Release（附 APK 217,957 B，md5 867356ec…），`config/latest.json` 指向 9.10/versionCode 100；本机已安装 9.10 并同步了 LSPosed 库的 apk_path（需重启 framework 才加载新 hook）。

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
- [ ] 待办：9.12 发 GitHub Release + latest.json；多机型 JSON 收录扩充；备份更新（留最新两份）。
- [x] 2026-12-20 9.12：多机适配完成。C1=配置文件 chown system:system（App 写入自动修属主）+ hook 切方案后回写 brightness.conf（切方案持久化，重启不丢，真机验证「切方案 slot=2 回写=true」）。C2=DeviceProfile 本机档案（传感器量程/原厂曲线/机型自采，拒绝采集退出；社区库只补 notes，本机读不到曲线时偏移功能报错关闭）；设置页档案卡（查看/复制/上报 Issue/AI 指导复制）。加固=hook 候选类名列表扩 4 个+未命中 dump 实存类名。真机验证：fixed 全链路（加工 138.8→150 下发生效）+ slot 切方案全链路 + 持久化。APK md5 acc9c81b v104。
- [x] 2026-12-20 9.12d（v105，md5 1ef70201）：修 App 启动即崩——lambda 在 dx 1.16 下无脱糖（NoSuchMethodError LambdaMetafactory），9 处 lambda 全改匿名内部类，dex 验证 metafactory=0，App 正常启动、无新 crash。**打包铁律：编译后 dex 必须 grep metafactory 确认为 0**。
- [x] 2026-12-20 9.12f（v107，md5 6975e740）：修「方案管理」启动自动弹出——refreshProfileDialog 在窗未开时会 showProfiles()（9.1 遗留副作用），prefetchSlots 回调一触发就拉窗。已改为窗未开时直接 return。另 9.12e：采集弹窗只问一次（profile_asked 标记）、拒绝不退出、设置页可手动补采。
- [ ] 待办：9.12 发 GitHub Release + latest.json；多机型 JSON 收录扩充；备份更新（留最新两份）。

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
