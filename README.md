# 🌙 月见 Tsukimi TV

为 Android TV / Google TV 打造的轻量追番播放器：
**Kazumi 规则找片源 · Bangumi 番剧信息与追番同步 · 弹弹 Play 直连与聚合弹幕 API**。

调研过程、设计取舍和路线图见 [docs/调研与设计.md](docs/调研与设计.md)。

| 首页 | 详情页 |
|:---:|:---:|
| ![首页](docs/images/home.jpg) | ![详情](docs/images/detail.jpg) |
| **播放器 · 换源面板（↓）** | **播放器 · 弹幕面板（↑）** |
| ![换源](docs/images/player-sources.jpg) | ![弹幕](docs/images/player-danmaku.jpg) |

> 截图为在 1920×1080 电视分辨率下无头渲染的真实界面（Bangumi 实时数据）。无头渲染环境画不出普通图片层，所以详情页的海报和背景图在截图里是空的，真机上会正常显示。

## 功能

- **快速起播**
  - 进入详情页就开始并发搜索全部规则。
  - 记住每部番上次能播的片源，下次直接用。
  - 对冲解析：首选源 3 秒没出流，就并行试下一个。
  - MacCMS 站点直接读取页面里的直链，不用等 WebView。
  - 嗅探时屏蔽图片、字体和样式表。
  - 播到 70% 时预解析下一集；缓冲 1 秒即开播。
- **片源更稳**
  - 订阅官方 KazumiRules，每天检查更新；GitHub 访问不了时自动走 ghfast / gh-proxy / GitCode 镜像。
  - 兼容 XPath 和 API 两种规则模式。
  - 记录规则健康度（成功率、解析耗时），失效的源自动沉底；播放出错自动换源。
  - **每日体检**：空闲时用《葬送的芙莉莲》对每个源走一遍"搜索 → 选集 → 解析"，失败的源找源时降权；播放时自动暂停。设置 → 片源规则里能看到结果，也能"立即体检"。
  - **登录墙快速跳过**：页面（含 iframe）出现登录框或"登录后观看"，3 秒内没拿到视频就放弃，不再干等 15 秒。
  - **验证码站点**（Kazumi 规则的 antiCrawlerConfig）：自动点按钮、规则脚本两类在后台完成；图片验证码会在详情页和换源面板标出"🔒 需要验证"，按确认后电视上显示验证码，用遥控器或手机输入，通过后自动重新搜索这个站点。
- **遥控器友好**
  - 顶部大字导航，全局界面缩放 80%–160%。
  - 焦点放大并加月光色描边；返回时焦点回到原来的位置；行尾不会“穿越”到别处。
  - 所有设置都用 ◀ ▶ 调节。
- **弹幕可调**：字号 50%–300%、不透明度、速度、显示区域、同屏数量、描边、时间偏移、屏蔽顶部/底部/彩色弹幕。自动匹配不对时，在弹幕面板里搜索当前服务并手动选集，之后各集按同样的顺序对齐。
- **按番记住片头片尾**：播放设置里"把当前位置记为片头结束 / 片尾开始"，以后这部番从头播放自动跳过片头，播到片尾直接下一集；◀ ▶ 可以 5 秒微调。
- **关联作品**：详情页底部列出前传、续集、剧场版、番外，一键跳过去。
- **手机控制台**：扫电视上的二维码，在手机上登录 Bangumi、配置弹幕服务和 WebDAV、输入搜索词和验证码、添加规则。播放时还能当遥控器（暂停、拖进度、上下集、跳片头、开关弹幕），也可以上传新版本安装包到电视、下载诊断日志。
- **语音搜索**：搜索页的 🎤 按钮（设备有语音识别时显示），遥控器的搜索键直接进入语音输入。
- **追番同步**：读写 Bangumi 收藏，一集看到 85% 时自动标记为看过；首页有“继续观看”，并支持断点续播。
- **WebDAV 备份与多台电视同步**：观看记录、断点、片头片尾标记、弹幕来源、播放与弹幕设置存到 `tsukimi/backup.json`；启动时拉取、退出播放时上传，观看记录按每部番的更新时间合并。令牌和密码不写进备份。

### 按条件找番

搜索页的输入框下面是一排筛选：年份、季度、地区、类型、来源、题材（可多选）、评分、排序。按确认键打开右侧的选项面板，单选项选中即生效，题材勾选完按返回键生效。不输入片名也可以，直接按条件浏览；还没搜索时提供「本季新番」「今年热门」「国产动画」「高分剧场版」「排行榜」等快捷入口。常用的条件组合按筛选栏最后的「☆ 收藏」放进快捷入口（再按一次取消）。结果往下翻会自动加载下一页（Bangumi 最多翻到约 1000 条）。

筛选走 Bangumi 的条目搜索接口：地区、类型、来源和大部分题材用公共标签，「异世界」「治愈」这类用用户标签。多个题材需同时满足。

## 遥控器按键

播放器以外：方向键移动，确认键打开，返回键回到上一层（在首页时先回到顶部 Tab，再按一次退出）。

播放器：

| 按键 | 作用 |
| --- | --- |
| 确认 / 播放暂停 | 播放 / 暂停 |
| ← / → | 快退 / 快进（默认 10 秒，按住加速，松开才跳转） |
| ↑ | 弹幕面板 |
| ↓ | 选集 / 换源 / 播放设置 |
| 菜单 | 播放设置 |
| 上一曲 / 下一曲 | 上一集 / 下一集 |
| 快退 / 快进 | ±30 秒 |
| 返回 | 先关面板，再隐藏进度条；2 秒内连按两次退出 |

## 构建与安装

需要 Android Studio（AGP 9.3）、Android SDK Platform 37（Studio 会提示下载）和 JDK 17+（Studio 自带即可）。

```bash
cp local.properties.example local.properties   # Studio 会自动写入 sdk.dir
./gradlew assembleRelease                       # 产物：app/build/outputs/apk/release/app-release.apk
adb connect <电视IP>:5555                        # 电视需开启 ADB 调试
adb install -r app/build/outputs/apk/release/app-release.apk
```

release 包已开启 R8 压缩（约 3 MB），并且直接使用 debug 签名，方便自用时覆盖安装。

### 弹幕服务

在电视「设置 → 弹幕服务」或手机控制台选择一种方式。两种方式各自保存配置和手动匹配，默认使用弹弹 Play 直连。

- **弹弹 Play 直连**使用开放平台 `AppId` 和 `AppSecret`。可在手机控制台填写，或通过 `local.properties` 中的 `dandanplay.appId`、`dandanplay.appSecret` 在构建时注入。此模式的简繁转换可在播放器里调节。[弹弹 Play 开放平台](https://doc.dandanplay.com/open/)
- **聚合弹幕 API**使用电视可访问的 `danmu_api` 地址，例如 `http://192.168.1.10:9321`，并按实例要求填写 Token。自动匹配优先请求实例已启用的 `dandan` 源，简繁转换遵循服务端配置。[danmu_api 部署与配置](https://github.com/huangxd-/danmu_api)

### 登录 Bangumi

在电视「追番」或「设置」页扫码打开手机控制台，按提示到 `next.bgm.tv/demo/access-token` 生成个人令牌，粘贴提交即可。令牌最长有效一年。

## 项目结构

```
app/src/main/java/com/panpan/tsukimi/
├─ AppGraph.kt          依赖容器（不使用 DI 框架）
├─ core/                网络、WebView/OkHttp 共用 Cookie、标题匹配、集数解析、诊断日志、更新安装
├─ data/
│  ├─ bangumi/          Bangumi v0 API
│  ├─ rule/             Kazumi 规则：模型、RuleEngine（XPath/API）、JsonPathLite、订阅仓库
│  ├─ resolve/          VideoSniffer：MacCMS 快速通道 + WebView 嗅探 + 登录墙识别；CaptchaSolver：站点验证码
│  ├─ danmaku/          弹弹 Play 直连与聚合弹幕 API
│  ├─ sync/             WebDAV 备份与多设备同步
│  └─ store/            设置（DataStore）、观看记录、源记忆、规则健康度与体检、按番设置、弹幕来源
├─ source/              SourceFinder：并发搜索、匹配、排序、对冲解析、预取；RuleProber：每日体检
├─ server/              手机控制台（NanoHTTPD + assets/console.html）
└─ ui/                  Compose for TV：home / detail / player / settings
```

## 测试

```bash
./gradlew :app:testDebugUnitTest                                       # 单元测试（含焦点回归测试）
LIVE_TEST=1 ./gradlew :app:testDebugUnitTest --tests '*LiveRulesTest*' # 联网用真实规则跑“搜索→匹配→剧集”
```

- `SearchFocusTest`：用 Robolectric 渲染真实界面，只按方向键/确认键，检查焦点落点（输入框不吞方向键、快捷入口和重置后焦点不乱跳、筛选面板关闭后焦点回到原来的筛选项）。第一次运行会下载 Robolectric 的 Android 运行库。
- `WebDavTest`：用本地迷你 WebDAV 服务验证读写、建目录、认证和备份文件格式。
- `RuleEngineTest`：规则解析，包括验证页识别（mutefun 的配置）。

开发时的联网测试结果（3 部番 × 18 条规则）：在网络可达的站点上，能匹配到正确条目并拿到剧集列表的通常有 11–15 条，单次搜索大多在 0.5–2 秒。

## 真机调试

调试包（debug）自带一套不依赖电视的调试工具，生产包里不包含：

- **屏幕左下角的调试遥控器**：方向键 / OK / 返回 / 菜单 / 播放暂停，点按钮等于按遥控器（事件标记为 D-pad 来源，并切回非触屏模式）。`🎮` 可以收起。
- **LOG**：在画面上方叠一层本应用的关键日志（选源、嗅探、播放器、探测结果），不用开 Logcat 也能看。
- **PRB（片源探测）**：在播放页按下后，把当前这集在所有候选源上逐个解析，并用 HTTP 探测拿到的地址，结果写进 LOG（标签 `SourceProbe`），用来批量找"搜得到但播不了"的源。
- 局域网控制台在调试包里多了 `/debug` 页面（截图、按键、读日志），地址会每分钟打印到 Logcat（标签 `TsukimiDebug`）。

推荐用 Android Studio 的 Running Devices 投屏看画面，配合上面的调试遥控器操作。

出问题时（生产包也可以）：扫码打开手机控制台，最下面"下载诊断日志"，里面有设备信息、WebView 版本、最近一次崩溃和运行日志。

## 更新到新版本

侧载应用没有商店帮忙升级，两种方式：

1. **手机上传**：手机下载好新的 APK，打开手机控制台 →「安装新版本」上传，电视上确认安装（第一次需要允许"月见"安装应用）。
2. **更新地址**：把 APK 和一个 `update.json` 放在任意 HTTP 地址或 WebDAV 上，在手机控制台填清单地址，之后在电视「设置 → 检查更新」：

```json
{ "versionCode": 4, "versionName": "0.3.0", "url": "tsukimi-tv-0.3.0.apk", "notes": "验证码站点、每日体检、WebDAV 同步" }
```

`url` 可以是相对清单的路径。`dist/update.json` 是当前版本的清单示例。

## 已知限制

- **部分站点需要登录才能看**（如 sorani、TvTFun）：识别到登录墙后 3 秒内跳过；暂不支持在电视上登录这些站点。
- **WebDAV 备份是本应用自己的格式**，和 Kazumi 的同步数据（事件日志 + Hive 数据库文件）不通用。
- **语音搜索依赖系统的语音识别**：很多国内盒子没有（或被厂商语音助手接管），这时不显示 🎤，可以用手机扫码输入。
- **电视主屏"继续观看"不做**：Google TV 上要经过 Google 认证审批，国内盒子的桌面也没有这一行；用应用首页的"继续观看"。
- **BT、Jellyfin/Emby 暂不做**。`SourceFinder` 的结构已为多种片源预留了位置。

## 许可

GPL-3.0。规则格式与解析逻辑参考了 [Kazumi](https://github.com/Predidit/Kazumi)（GPL-3.0），交互设计参考了 [Animeko](https://github.com/open-ani/animeko) 与 [Izuko TV](https://github.com/GrahamZen/izuko-tv)（没有使用它们的源码）。
本应用不提供任何视频内容，所有片源均来自第三方规则与站点，仅供个人学习使用。
