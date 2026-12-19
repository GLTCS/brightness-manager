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

- [ ] 重启 framework 后验证自动页：建规则能否保存到 /data/system/brightness_rules.conf 并生效。

## 踩坑记录

- 踩坑一律记入错误记录（/sdcard/Download/AiWork/错误记录/，卡名带项目前缀），此处只留指针。
