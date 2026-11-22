# 🌙 月见 Tsukimi TV

为 Android TV / Google TV 打造的轻量追番播放器：
**Kazumi 规则找片源 · Bangumi 番剧信息与追番同步 · 弹弹play 弹幕**。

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
- **遥控器友好**
  - 顶部大字导航，全局界面缩放 80%–160%。
  - 焦点放大并加月光色描边；返回时焦点回到原来的位置；行尾不会“穿越”到别处。
  - 所有设置都用 ◀ ▶ 调节。
- **弹幕可调**：字号 50%–300%、不透明度、速度、显示区域、同屏数量、描边、时间偏移、屏蔽顶部/底部/彩色弹幕、简繁转换。
- **手机控制台**：扫电视上的二维码，在手机上登录 Bangumi、填写弹弹play 凭证、输入搜索词、添加规则。
- **追番同步**：读写 Bangumi 收藏，一集看到 85% 时自动标记为看过；首页有“继续观看”，并支持断点续播。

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

### 弹幕（弹弹play）

弹弹play 开放平台需要 AppId/AppSecret。到 [doc.dandanplay.com/open](https://doc.dandanplay.com/open/) 申请，个人项目也可以申请。凭证有两种填法：

- 写进 `local.properties`（`dandanplay.appId`、`dandanplay.appSecret`），构建时注入；
- 或者装好后在电视上打开「设置」，用手机扫码打开控制台填写。

### 登录 Bangumi

在电视「追番」或「设置」页扫码打开手机控制台，按提示到 `next.bgm.tv/demo/access-token` 生成个人令牌，粘贴提交即可。令牌最长有效一年。

## 项目结构

```
app/src/main/java/com/panpan/tsukimi/
├─ AppGraph.kt          依赖容器（不使用 DI 框架）
├─ core/                网络、标题匹配、集数解析
├─ data/
│  ├─ bangumi/          Bangumi v0 API
│  ├─ rule/             Kazumi 规则：模型、RuleEngine（XPath/API）、JsonPathLite、订阅仓库
│  ├─ resolve/          VideoSniffer：MacCMS 快速通道 + WebView 嗅探
│  ├─ danmaku/          弹弹play 客户端（签名）
│  └─ store/            设置（DataStore）、观看记录、源记忆、规则健康度
├─ source/              SourceFinder：并发搜索、匹配、排序、对冲解析、预取
├─ server/              手机控制台（NanoHTTPD + assets/console.html）
└─ ui/                  Compose for TV：home / detail / player / settings
```

## 测试

```bash
./gradlew :app:testDebugUnitTest                                       # 单元测试
LIVE_TEST=1 ./gradlew :app:testDebugUnitTest --tests '*LiveRulesTest*' # 联网用真实规则跑“搜索→匹配→剧集”
```

开发时的联网测试结果（3 部番 × 18 条规则）：在网络可达的站点上，能匹配到正确条目并拿到剧集列表的通常有 11–15 条，单次搜索大多在 0.5–2 秒。另外，有 1 条规则需要验证码，暂不支持。

## 真机调试

调试包（debug）自带一套不依赖电视的调试工具，生产包里不包含：

- **屏幕左下角的调试遥控器**：方向键 / OK / 返回 / 菜单 / 播放暂停，点按钮等于按遥控器（事件标记为 D-pad 来源，并切回非触屏模式）。`🎮` 可以收起。
- **LOG**：在画面上方叠一层本应用的关键日志（选源、嗅探、播放器、探测结果），不用开 Logcat 也能看。
- **PRB（片源探测）**：在播放页按下后，把当前这集在所有候选源上逐个解析，并用 HTTP 探测拿到的地址，结果写进 LOG（标签 `SourceProbe`），用来批量找"搜得到但播不了"的源。
- 局域网控制台在调试包里多了 `/debug` 页面（截图、按键、读日志），地址会每分钟打印到 Logcat（标签 `TsukimiDebug`）。

推荐用 Android Studio 的 Running Devices 投屏看画面，配合上面的调试遥控器操作。

## 已知限制

- **部分站点需要登录才能看**（如 sorani、TvTFun），目前会在 15 秒解析超时后自动跳过。
- **弹幕需要弹弹play 开放平台的 AppId / AppSecret**：填在 `local.properties` 或手机控制台里，没有凭证时播放器会提示"弹幕未配置"。
- **需要验证码的规则（如 mutefun）暂不参与自动选源**，电视上的验证码交互计划在 M2 做。
- **BT、Jellyfin/Emby 尚未实现**。`SourceFinder` 的结构已为多种片源预留了位置。

## 许可

GPL-3.0。规则格式与解析逻辑参考了 [Kazumi](https://github.com/Predidit/Kazumi)（GPL-3.0），交互设计参考了 [Animeko](https://github.com/open-ani/animeko) 与 [Izuko TV](https://github.com/GrahamZen/izuko-tv)（没有使用它们的源码）。
本应用不提供任何视频内容，所有片源均来自第三方规则与站点，仅供个人学习使用。
