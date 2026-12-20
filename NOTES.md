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
- [ ] 多机适配 C1（chown system 方案）与 C2（按机型自动选配置）未做。
- [ ] 多机适配 C1（chown system 方案）与 C2（按机型自动选配置）未做。

## 关键决定（续）

- 2026-12-20：aapt2 link **必须带 --auto-add-overlay**，否则 manifest meta-data 的 value 全部丢失 → LSPosed 静默不加载（xposedmodule=false）。排查了三小时，最后用 aapt2 dump xmltree 对比 9.10 发现。
- 2026-12-20：直接覆盖 LSPosed modules_config.db 会造成 lspd 持有已删除的 wal 句柄（(deleted)），缓存旧 apk_path → 注入静默失败。正确顺序：写回 db → killall lspd → nohup sh daemon 拉起 → killall system_server。killall lspd 后它**不会自愈**，必须手动 sh /data/adb/modules/zygisk_lsposed/daemon。
- 2026-12-20：currentBrightness 在 system_server 里没有 ContentResolver，反射 ActivityThread.currentActivityThread().getSystemContext().getContentResolver() 读 settings 表最可靠；mDisplayPowerRequest.screenBrightness 只作兜底。
- 2026-12-20：暗环境（lux<5）系统会置 mAmbientLuxValid=false 且 mScreenAutoBrightness=NaN；规则回退时若不强写会全黑。条件改为 lux>=0 即接管。

## 踩坑记录

- 踩坑一律记入错误记录（/sdcard/Download/AiWork/错误记录/，卡名带项目前缀），此处只留指针。
