<img src="docs/previews/launcher.png" width="88" alt="轻跃图标">

# 轻跃 · LiteLeap

[下载最新正式版](https://github.com/kefanlee/LiteLeap/releases/latest) · [版本记录](https://github.com/kefanlee/LiteLeap/releases) · [反馈问题](https://github.com/kefanlee/LiteLeap/issues)

开源免费的 Android 广告自动跳过工具，支持 Android 7.0 及以上的手机、平板与折叠屏，适配**红果短剧**和**红果免费漫剧**。

> **免责声明**：本项目永久开源免费，**仅供个人技术学习与研究交流使用**，严禁商用或倒卖。如您是通过付费购买或有偿代装获得本软件，请立即申请退款并直接举报售卖者。本工具仅使用 Android 系统无障碍服务与可选本地 VPN DNS 过滤，不破解、不修改任何第三方客户端，使用风险由使用者自行承担。

## 界面预览

<img src="docs/previews/home.png" width="195" alt="首页"> <img src="docs/previews/rules.png" width="195" alt="跳过规则"> <img src="docs/previews/tools.png" width="195" alt="工具"> <img src="docs/previews/night.png" width="195" alt="深色模式">

## 主要功能

- **极速跳过**：支持跳过开屏/插屏按钮、倒计时广告及无倒计时广告；开启「快速跳过模式」自动接管延迟，识别后即刻触发。
- **画面型广告识别**：无文字提示时也能通过控件布局识别直播、推荐流自绘小游戏、试玩及横屏推广广告，并避开正常剧集控件防止误滑。
- **本地 DNS 精准拦截（可选）**：通过本地 VPN 过滤巨量引擎、穿山甲及红果广告视频流域名（不误伤正片播放），支持自定义黑名单与 `!域名` 白名单。
- **后台保活与便捷控制**：首页支持今日/累计跳过统计、一键暂停与一键关闭服务；规则页提供防杀后台引导、从最近任务隐藏及静默保活通知。
- **应用内更新与反馈**：支持自动检测 GitHub 最新正式版、校验签名后一键下载安装（可随时关闭提醒）；内置可调透明度的白色反馈悬浮球与最近 100 条运行日志查看。

## 安装与使用

1. 前往 [Releases 最新正式版](https://github.com/kefanlee/LiteLeap/releases/latest) 下载 `.apk` 安装，首次打开阅读并同意免责声明。
2. 在首页点击「开启无障碍服务」，启用「轻跃 · 自动上滑」。
3. 点击「打开红果」即可自动运行；如需进一步减少广告，可在首页开启「拦截广告请求」，或在红果「设置 → 关于红果 → 了解与管理广告推送」中关闭个性化与程序化广告。

> **防掉线提示**：国产系统（华为/小米/OPPO/vivo 等）一键清理后台时可能连带关闭无障碍服务，建议在「规则 → 防杀后台保活」中完成电池白名单与自启动设置，并在多任务界面下拉锁定本应用。

## 从源码构建

需要 JDK 17 与 Android SDK 34：

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
```

## 项目来源与参考

本项目基于 [lifeiyu-44/hongguo-ad-skipper](https://github.com/lifeiyu-44/hongguo-ad-skipper/tree/5da441208ecbaaf07a8f23385c48f859cc9c4f48) 二次开发，并参考了以下开源社区方案：

- **GKD 规则与控件快照**：[baidu0013/hongguo-short-drama-gkd](https://github.com/baidu0013/hongguo-short-drama-gkd/blob/main/gkd.json5)、[Lin-arm/GKD_subscription](https://github.com/Lin-arm/GKD_subscription/blob/main/src/apps/com.phoenix.read.ts)
- **精细化红果/番茄 DNS 规则**：[abclq/home-dns-adblock](https://github.com/abclq/home-dns-adblock)
- **无障碍跳过实践**：[clarithromycine/ad-auto](https://github.com/clarithromycine/ad-auto)
