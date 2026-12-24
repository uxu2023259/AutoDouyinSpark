# 抖音自动续火花助手

面向 Windows 的抖音创作者中心多账号自动续火花桌面程序。每个账号拥有独立登录态、配置、调度器和发送记录；程序通过 Playwright 与内置 Chromium 完成低频、可核验的页面操作，同时兼容创作者中心**旧版私信页**与灰度中的**新版 PC IM SaaS**。

[![自动发布](https://github.com/uxu2023259/AutoDouyinSpark/actions/workflows/auto-release.yml/badge.svg)](https://github.com/uxu2023259/AutoDouyinSpark/actions/workflows/auto-release.yml)
[![最新版本](https://img.shields.io/github/v/release/uxu2023259/AutoDouyinSpark?label=最新版本)](https://github.com/uxu2023259/AutoDouyinSpark/releases/latest)
[![运行环境](https://img.shields.io/badge/运行环境-Windows%2010%2F11-0078D4)](https://github.com/uxu2023259/AutoDouyinSpark/releases/latest)

> 本程序只适用于你拥有或获授权操作的账号。它不会绕过登录、扫码、验证码、风控或平台安全校验，也不应被用于骚扰、刷屏或未经同意的营销。

<!-- current-project:start -->
## 当前版本与使用要点

**当前版本：** `1.0.72`（`pom.xml`、`plugin.yml`、`build/version.json` 三处同步）

1.0.72 完成**旧版私信页与灰度新版 PC IM SaaS 两种 UI** 的真实页面验证与修复：忽略 Slate 编辑器尾随的零宽空格、被滚动容器裁剪的会话行先滚入视口、登录窗口请求立即抢占名单处理、无界面时裁剪媒体/字体并保留暖浏览器、手动发送与窗口尺寸策略等。

- 开启前请先确认：名单、发送时间、消息内容，以及登录窗口已完成扫码。
- 出现登录失效或安全验证时会暂停自动发送，人工处理后再继续。
- 详细变更见 [CHANGELOG.md](CHANGELOG.md)，操作步骤见 [docs/使用说明.md](docs/使用说明.md)。
<!-- current-project:end -->

## 核心能力

| 能力 | 当前实现 |
| --- | --- |
| 多账号隔离 | 支持新增、切换、重命名和归档账号；配置、状态、截图与浏览器资料按账号隔离。 |
| 每日计划 | 每个账号每天从一个本机 `HH:mm` 时间开始处理名单；未确认目标会持续重试。 |
| 手动发送 | 顶部「立即发送一次」按需立刻跑一轮名单（无界面、忽略发送时间与今日状态）；账号处于人工暂停或名单为空时不会执行。 |
| 精确选人 | 只接受完整用户名匹配；相似名称不匹配；多个不同会话身份的同名用户会逐个尝试。 |
| 页面兼容 | 自动识别旧版私信页与灰度新版 PC IM SaaS，无需手动切换；两种 UI 均有离线浏览器流程测试与真实页面验证。 |
| 整表扫描 | 左侧会话列表按真实滚动容器逐屏扫描，目标排在首屏之外也能命中。 |
| 点击安全 | 目标行会先滚入可视范围，并用 `elementFromPoint` 复核点击坐标；被滚出/遮挡时重新复检而不是盲点。 |
| 结果核验 | 仅在正确会话中检测到**新增的己方消息气泡**才判定成功；输入框清空与接口响应不能单独作为成功依据。 |
| 逐人进度 | 每个用户独立持久化结果与重试进度；未找到、未确认、暂停都会显示，不会误报全员完成。 |
| 覆盖优先 | 只有确认送达才停止该用户重试；不确定结果会继续重试，因此可能重复发送，重试没有次数上限。 |
| 低资源自动化 | 无界面发送时跳过媒体/字体请求；下一次重试在 5 分钟内时保留暖浏览器；名单完成或暂停后关闭 Chromium。 |
| 窗口策略 | 手动打开的登录/聊天窗口保持你调整后的尺寸；固定 1280×900 视口只用于无界面自动化。 |
| 快速响应 | 点击「打开登录/聊天页」立即登记请求：正在处理的名单当前用户结束即让出，不再等整轮跑完。 |
| 本机存储 | 配置、日志和登录态默认只保存在当前 Windows 用户目录，不由程序主动上传。 |

## 页面兼容：旧版与灰度新版

程序按页面结构自动识别当前加载的是哪一版私信 UI，两种 UI 使用同一套流程：**完整用户名匹配 → 整表滚动扫描 → 点击并确认切换 → 输入并校验 → 点击发送 → 新己方气泡核验**。

| 检查点 | 旧版私信页 | 灰度新版 PC IM SaaS |
| --- | --- | --- |
| 会话列表 | `ReactVirtualized` 虚拟网格 + `li.semi-list-item` | `[data-e2e='conversation-item']` + `.conversationConversationListwrapper`（可滚动） |
| 会话名称 | `item-header-name-*` | `.conversationConversationItemtitle` |
| 会话身份 | 无稳定属性时退化为“名称+滚动位置”；名称唯一即可定位 | 头像资源路径 / 数据属性 |
| 切换确认 | 选中行 + 聊天标题 | 会话项选中态 + 聊天标题 |
| 输入框 | `chat-input-*[contenteditable]` | `[data-e2e='msg-input'] [data-slate-editor='true']` |
| 发送按钮 | `button.semi-button`（`disabled` 属性） | SVG `.messageMsgInputpublishBtn`（红色可用态） |
| 己方气泡 | `box-item-* is-me-*` + `text-item-message-*` | `messageMessageBoxisFromMe` + `.MessageItemTextbubbleTextContent` |

两种 UI 都覆盖的细节：

- 整份列表滚动扫描；首屏之外的会话也能被发现。
- 目标行先滚入可视区并复核点击命中；被滚动容器裁剪（overscan）时同样会滚入再点。
- 新版 Slate 编辑器文本末尾的零宽空格（U+200B）在比较前统一剔除，不再误报“输入内容不一致”。
- 登录判断只在会话列表缺失时才看整页文本：预览或私信正文里出现“验证码/登录后”不会误判登录失效。
- 发送前确认发送按钮已进入可用态；发送后只认新增的己方气泡。
- 页面列表重绘、元素暂时不可见或检测超时不会直接销毁正常浏览器。

离线回归页面位于 `app/src/test/resources/offline-chat-legacy.html`、`offline-chat-long-list.html`、`offline-chat-saas.html`，由内置 Chromium 真实渲染后跑完整自动化流程。

## 下载与首次运行

1. 打开 [最新 Release](https://github.com/uxu2023259/AutoDouyinSpark/releases/latest)，下载 `douyin-auto-spark-版本-windows.zip`。
2. 完整解压压缩包。不要只复制启动文件，也不要直接在压缩包中运行。
3. 优先双击 `抖音自动续火花助手.exe`；若发布包提供便携入口，则双击 `抖音自动续火花助手.bat`。
4. 如果没有出现窗口，运行同目录下的 `启动诊断.cmd` 查看中文诊断信息。
5. 在左侧账号工作区选择账号，点击“打开登录/聊天页”。
6. 在内置 Chromium 中手动完成抖音创作者中心登录，并保持程序运行至少 15 秒以保存登录态。
7. 每行填写一个完整用户名，设置每日发送时间和消息内容，再点击“保存当前账号”或“保存当前账号配置”。
8. 启用每日自动发送；到达设定时间后程序会逐个处理名单，并在日志中记录每人的结果。

自动发送默认使用无界面浏览器，并在当天名单处理完成或暂停后关闭 Chromium；手动打开的登录窗口会保持可见，直到用户关闭。需要马上补发或验证时，可用顶部的「立即发送一次」。

完整操作说明见 [docs/使用说明.md](docs/使用说明.md)，常见故障见 [docs/常见问题.md](docs/常见问题.md)。

## 发送与调度原则

- 名单每行对应一个指定用户名；只处理完整名称匹配的会话，不会选择相似名称。
- 左侧会话列表会被完整滚动扫描，目标排在首屏之外同样能命中；已渲染但被滚动容器裁剪或位于可视区域之外的会话行，会先滚到可视范围并确认点击坐标命中后才点击。
- 多个不同会话身份拥有同一完整名称时会逐个发送；可能把消息发给多个同名用户。
- 暂时找不到时会保留为未确认并持续重试，直到找到并核验成功。
- 每个用户的结果单独保存；一位用户失败不会让其他用户被跳过。
- 仅确认成功会结束该用户当天的重试；不确定结果也会重试，因此可能重复发送。
- 重试间隔从 1 分钟开始按 1、2、4、8、16、32 分钟递增并封顶 60 分钟，不设尝试次数上限。
- 页面列表重绘、元素暂时不可见或检测超时不会直接销毁正常浏览器。
- 登录失效或出现安全验证时暂停自动发送，等待人工处理。
- 「立即发送一次」是唯一的立即执行入口：确认后以无界面模式对名单每位用户各尝试一次，忽略每日发送时间、今日确认状态与重试退避；结果写入今日记录，因此可能与当天的自动发送重复。账号处于人工暂停或名单为空时拒绝执行。手动发送结束后恢复该账号原本的浏览器设置，不修改配置。
- 名单处理期间点击「打开登录/聊天页」：当前这位用户处理完立即让出并打开窗口，剩余用户保持待确认，不会等整份名单跑完。

## 资源占用与浏览器策略

- **无界面资源裁剪**：自动发送时跳过媒体（视频/音频）与字体请求，页面结构与文字保持不变；实测页面加载期 CPU 约降三成、工作集约降一成。手动打开的登录窗口不做裁剪，界面保持完整。图片与统计类脚本**不**裁剪（实测裁剪它们会让会话列表加载失败或行塌陷）。
- **暖浏览器**：名单处理结束后，如果下一次重试在 5 分钟内，保留浏览器而不是立刻关闭再重启，省掉一次冷启动（约 1.5–3 秒挂钟时间 + 5–7 秒累计 CPU 与整页加载）。名单全部确认、账号暂停、任务停用或重试间隔变长时会正常关闭。
- **窗口尺寸**：手动打开的登录/聊天窗口保持你调整后的尺寸，页面跟随窗口重排；窗口大小不影响选人（选人依据完整昵称，布局判断使用相对比例，实测 700×500 到 1920×1080 均可正常定位）。无界面自动发送内部固定 1280×900 视口。
- **登录窗口优先**：点击「打开登录/聊天页」后请求立即生效，不会被正在运行的名单处理挡住；如果浏览器资料目录被刚关闭的 Chromium 子进程短暂占用，会先等待约 5 秒再判定。

## 本地数据

运行数据默认位于 `%APPDATA%\DouyinAutoSpark`：

| 路径 | 内容 |
| --- | --- |
| `accounts.json` | 账号注册表、当前选择与全局启动设置。 |
| `accounts/<账号ID>/config.json` | 当前账号的每日时间、指定用户和消息内容。 |
| `accounts/<账号ID>/state.json` | 每位用户本日的处理结果与账号暂停状态。 |
| `accounts/<账号ID>/browser-profile` | Chromium 登录态，属于敏感数据。 |
| `accounts/<账号ID>/screenshots` | 失败截图，可能包含私信页面信息。 |
| `archived-accounts` | 已归档账号的完整数据。 |
| `logs` | 按日期写入的中文运行日志。 |

不要上传或分享 `browser-profile`、真实日志、失败截图、二维码、Cookie、Token 或包含真实私信的页面快照。详细边界见 [docs/安全与合规.md](docs/安全与合规.md)。

## 仓库结构

```text
app/src/main/java/com/douyin/autospark/  Java 桌面程序与自动化核心
app/src/main/resources/                 页面自动化脚本（旧版/新版 UI 选择器、核验与重试逻辑）
app/src/test/java/                      单元、脚本安全与离线浏览器流程测试
app/src/test/resources/                 脱敏离线页面（旧版/长列表/新版 SaaS）
docs/                                   用户、排障、安全和开发文档
.github/                                问题模板与自动发布工作流
build.ps1                               统一测试、升版和 Windows 打包入口
build/version.json                      当前构建基准版本
pom.xml                                 Maven 与 Java 21 配置
plugin.yml                              项目入口与版本元数据
```

仓库只保留当前 Java 桌面程序。历史浏览器扩展实现已经停止维护，不再参与构建或发布。

## 开发与构建

维护环境：Windows 10/11 x64、JDK 21、Maven、PowerShell 7。首次构建需要网络下载 Maven 依赖和 Playwright Chromium。

```powershell
node --check app/src/main/resources/content-automation.js   # 页面脚本语法检查
mvn -DskipTests=false test                                   # 单元 + 脚本安全 + 离线浏览器流程测试
pwsh -ExecutionPolicy Bypass -File .\build.ps1                # 测试、递增补丁版本并生成 Windows 发布包
pwsh -ExecutionPolicy Bypass -File .\build.ps1 -Version 1.0.72 -SkipTests   # 指定版本的构建（发布工作流使用）
```

- `build.ps1` 会执行测试、递增补丁版本（或采用 `-Version` 指定值）、同步 `pom.xml`、`plugin.yml` 与 `build/version.json`，清空 `PLUGIN`，然后只生成本次 Windows 压缩包。普通用户无需单独安装 Java 或浏览器。
- 浏览器流程测试默认使用 `build/bundled-browsers` 里的内置 Chromium；如果当前环境无法启动内置 Chromium，可用 `-Dautospark.test.chrome=<chrome.exe 路径>` 指定本机 Chrome/Chromium 运行。
- Windows 本地构建会优先用 `jpackage` 生成 `.exe` 镜像；GitHub Runner 无法生成 `jpackage` 镜像时会自动使用便携目录 + `.bat` 启动入口（含完整 Java 运行时）。

更多维护细节见 [docs/开发与发布.md](docs/开发与发布.md) 和 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 自动发布

发布由 [自动构建并发布版本](https://github.com/uxu2023259/AutoDouyinSpark/actions/workflows/auto-release.yml) 工作流负责，**由 `v版本号` 标签触发**：

1. 推送形如 `v1.0.72` 的标签到 GitHub。
2. 工作流检出该标签，校验标签格式与版本号一致。
3. 执行 `build.ps1 -Version <版本号> -SkipTests` 生成 Windows 压缩包。
4. 校验 `build/version.json` 与产物存在，生成发布说明。
5. 创建 GitHub Release（Latest）并上传 `douyin-auto-spark-<版本号>-windows.zip`，同时上传工作流构建产物。

本地发布步骤：

```powershell
# 1) 同步版本号到 pom.xml、plugin.yml、build/version.json 并提交
# 2) 推送 main
git push origin main
# 3) 打标签并推送，触发构建与 Release
git tag v1.0.72
git push origin v1.0.72
```

> 仅修改文档不会触发发布；需要发布时请按上面的版本规则打标签。

## 相关文档

- [使用说明](docs/使用说明.md)
- [常见问题](docs/常见问题.md)
- [安全与合规](docs/安全与合规.md)
- [开发与发布](docs/开发与发布.md)
- [更新日志](CHANGELOG.md)
- [安全问题反馈](SECURITY.md)

## 许可证

仓库当前未声明开源许可证。未获得作者明确授权前，请勿复制、分发或商用本项目代码与构建产物。
