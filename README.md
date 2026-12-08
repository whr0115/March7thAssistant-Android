<div align="center">
  <h1 align="center">
    <img src="./assets/screenshot/March7th.png" width="200">
    <br/>
    March7thAssistant · 安卓二改
  </h1>
</div>

> [!IMPORTANT]
> 本仓库是 [moesnow/March7thAssistant](https://github.com/moesnow/March7thAssistant) 的**非官方安卓二改**，与原作者及上游项目无任何关系，未参与、未审阅、未授权、未背书。
> 基于上游 **v2026.12.6** 安卓实现二次改造，**仅保留安卓端**，桌面端、官网与命令行外壳源码已移除。
> 这是个人二改版本，可能存在 bug，不保证稳定性，使用前请自行确认风险；完整功能与正式支持请前往上游原项目。
> App 冷启动时会再次弹出同样的免责提示，确认后（或点「不再提示」）才进入主界面。

**仓库地址**：GitHub [whr0115/March7thAssistant-Android](https://github.com/whr0115/March7thAssistant-Android)（Gitee 仅作代码镜像，不承载发布资产）
**上游地址**：[moesnow/March7thAssistant](https://github.com/moesnow/March7thAssistant)
**上游文档**：[使用教程](https://m7a.top/docs/#/assets/docs/Tutorial) ｜ [安卓版使用教程](https://m7a.top/docs/#/assets/docs/Android) ｜ [FAQ](https://m7a.top/docs/#/assets/docs/FAQ)（上游文档里的 Windows / Docker 章节不适用于本仓库）

---

## 这个仓库里有什么、没有什么

**有**：`Android/` 安卓工程（Kotlin / Jetpack Compose / Chaquopy）、安卓 CI，以及打进 APK 的 Python 运行时（`module/`、`tasks/`、`utils/`、`assets/`）。

**没有**：`app.py`、`main.py`、桌面 GUI、官网 `website/`、文档站 `docs/`、Docker 入口、Windows 打包脚本。

> 仓库里的 `.py` 文件**不是电脑版源码**：它们由 `Android/app/build.gradle` 的 `stageProjectAssets` 打进 APK，供 Chaquopy 在手机上执行，删掉会直接导致出包失败。
> 本仓库**只改安卓，不碰 PC**。货币战争、差分宇宙等玩法上游自身尚未提供触屏 / 安卓实现，本仓库同样不提供；上游安卓界面里也明确标注「请使用电脑版」。

---

## 二改了什么

### 旧手机优先
- **运行档位**：`省电`（默认）/ `均衡`。省电档不渲染游戏预览卡片，因此不再向 device-service 拉取 1280×720 原始帧，并跳过彩蛋动画；**切到省电档时会先弹提示说明「预览会被关掉」**，不会让人以为预览坏了。均衡档保留只读预览，卡片上新增**全屏按钮**，可放大到整屏看（同一时刻只保留一路取帧连接，不加重旧手机）。
- 预览刷新 **1fps**（原图直传、不缩放、无常驻点按连接），压低旧手机的持续 CPU / IO 开销。
- 起流「加载中」遮罩前置于所有点击与排队分支，避免排队阶段误点、误报 `cloud_app_input_unconfirmed`。
- **拟人化点击**：云游戏大厅 / 排队 / 弹窗的大按钮在 OCR 文字框内**随机取点**（留 15% 边距），不再每次戳同一个像素；所有触摸注入在发给 device-service 前还会再做一次 ±9px 坐标抖动，避免固定轨迹。配置项 `adb_tap_jitter_px` 可调整或设为 0 关闭。零新增依赖、零常驻开销。

### 云·星穹铁道与排队
- 支持 `com.miHoYo.cloudgames.hkrpg` 在**后台虚拟屏**代肝，权限走 Shizuku 或 Root。
- 免费队列预计等待**达到或超过阈值（默认 ≥30 分钟）**时，弹窗询问是否临时改用星云币时长，同时发**通知栏提示（带震动）**；离开 App 也能看到，点开回到弹窗。60 秒不回应按继续免费排队处理，不会卡住任务线程。
- 阈值可配 `15 / 30 / 45 / 60 / 90` 分钟（默认 30），弹窗可关闭；关闭后直接继续免费排队。区间写法（如「20~30分钟」）按上限算。
- **通知权限**：Android 13+ 在首次点「开始任务」时申请 `POST_NOTIFICATIONS`；Android 12 及以下没有运行时权限框，但可在系统设置里关掉通知——设置页的「通知」行会显示状态并一键跳去开启。权限/渠道被关时，排队询问仍以 App 内弹窗呈现，并在日志里明确提示，不会静默丢失。
- 与上游「使用付费时长」开关共存：开关打开时直接走快速通道，不重复弹窗。

### 授权方式自动排序
- 权限引导页按本机检测结果**动态排序**：检测到 Shizuku（含 Sui / 兼容实现）就排第一；检测到 Root 就排第一；两个都没有就把**「无线调试」**排第一；要复制命令的「命令直连」永远垫底。首次打开自动选中一次，之后尊重用户手动切换。
- 被动检测，不弹 Root 授权框、不启动服务；排序每次刷新仍按检测结果重排。

### 无线调试：全程不用电脑
- 小助手**自带 Shizuku 安装包**：离线安装 → 开「无线调试」→ 在通知栏输入系统给的 6 位配对码 → 启动 → 回小助手授权。激活后走的就是 Shizuku 那条执行路径，权限等价，不用电脑、不用数据线。
- 如实说明边界：Android 不允许普通 App 直接给自己 shell 权限，所以这一步由内置的那份授权服务完成；配对码由用户自己在通知栏输入，App 不读系统弹窗、不碰回环 adbd。Android 11+ 可用，重启后需再点一次「启动」。

### 不装 Shizuku：命令直连（兜底）
- 权限页第三档 **「ADB 直连」**：在电脑 ADB / 无线调试 / Termux 里**执行一次可复制的命令**，以 shell UID 拉起设备端服务；App 之后直连 `127.0.0.1:27333`，不再依赖 Shizuku 或 Root。
- 引导页分两块办理：**电脑 ADB**（USB 调试后粘贴命令）与 **无线调试**（Android 11+，跳开发者选项，`adb pair` 配对码 → `adb connect` → 执行同一命令）。
- 命令自带自动重拉循环：设备端是单会话，一轮结束后退出，脚本约 1 秒后重新拉起，等待窗口 10 分钟，旧手机不会被反复起进程拖慢。
- **系统边界如实说明**：Android 禁止普通 App 直接消费 ADB 能力，App 不能自举 shell 权限、不碰回环 adbd、不读配对码；必须用户从外部执行一次。手机重启后要重来。不想用 Shizuku 又没电脑时，优先走无线调试。

### 更新与下载
- **发布通道只有本仓库的 GitHub Releases**：版本、更新公告、文件大小、SHA-256 全部由 GitHub API 提供。Gitee 不允许上传 100 MB 以上的资产，Mirror酱是付费 CDK 服务，两者都已移除。
- 因为 GitHub 在国内较慢，下载线路除 **GitHub 直连**外还内置 **7 个免费加速镜像**（ghproxy.net / gh-proxy.com / ghfast.top / ghproxy.cn / hub.gitmirror.com / github.moeyy.xyz / gh.llkk.cc）。它们只是同一份 GitHub Release 资产的反向代理，**不发布新版本、不提供校验值**。
- 镜像站容易失效：下载时会从你选中的线路开始**自动依次尝试全部镜像，最后回到 GitHub 直连**，界面实时显示正在尝试哪一条；全失败给出「已尝试 N 条线路」的诊断。GitHub 直连支持断点续传，镜像一律从 0 开始（反向代理的 Range/206 不可信）。
- 下载支持临时文件清理；**仅 Wi-Fi 自动检查更新**（可在设置里关闭，手动检查不受影响）。
- App 内「项目主页」指向 GitHub。注意：**代码只推 GitHub `main`**，Gitee 由镜像自动同步，不参与更新。

### 兑换码
- **填一次就记住**：待兑换列表永久保留，已用过的单独记账并自动跳过，不会重复点按。
- 首次安装自动预填 5 个内置长期国服码（`SR8888`、`IFYOUAREREADINGTHIS`、`farewell`、`creationnymph`、`omega`）。
- **前瞻直播新码提示**：冷启动拉取在线兑换码表，与上次见过的码比对，出现新码时弹窗提示，点「加入并稍后兑换」即并入待兑换列表；6 小时节流，联网全失败时静默、不误报。
  > 不监听「直播结束」事件（没有可靠事件源，且常驻轮询会拖累旧手机），改为**码表一更新就提示**，实质覆盖前瞻场景；若上游未更新码表，则检测不到新码。

### 界面与提示
- 冷启动**非官方二改免责弹窗**（返回键、点击外部都不可跳过），可点「不再提示」永久关闭。
- 本轮结果卡片补「完成 X / Y 步」统计。
- **任务完成接管**：一轮全部成功、收尾关游戏之前，通知栏问「我接管，继续玩 / 不用，关停游戏」。选接管会停掉看门狗、把**仍在运行的游戏移到手机主屏前台**，恢复音量后退出小助手自己（进程一起停），只留游戏运行、不重新排队；选关停或 60 秒不点则照常关闭游戏。可在设置里关掉，关掉后直接关停。
- 设置里集中提供：运行档位、排队弹窗开关与阈值、仅 Wi-Fi 检查、自动检查新兑换码、任务完成后询问是否接管。

### 来自上游 v2026.12.6 的底子
日常 / 每日实训 / 清体力 / 兑换码、云游戏排队重试额度、息屏唤醒与保活、冻结恢复误断连修复、虚拟屏焦点、启动超时与报错截图等，均沿用上游实现，未做平行重写。上游后续更新时，本仓库尽量只合并不冲突的部分，避免二改补丁被覆盖。

---

## 界面展示

![安卓版界面](assets/screenshot/README_Android.png)

---

## 下载与安装

本仓库**不产出 APK**，也不建议整仓拉依赖或本地跑 Gradle。每次推到 `main` 后由云端 [Android CI](https://github.com/whr0115/March7thAssistant-Android/actions) 自动构建：

1. 打开 **Actions → Android CI** 最新一次运行，等它变绿
2. 页面底部 **Artifacts** 下载 `android-ci`
3. 解压后取 **`app-debug.apk`** 安装（`app-release-unsigned.apk` 未签名，装不上）
4. 若提示「签名冲突 / 应用未安装」，先卸载旧版再装

正式签名版需打与 `assets/config/version.txt` 一致的 tag 并配置签名密钥 secrets；App 内升级只认本仓库 GitHub Release 里的安卓资产（`March7thAssistant_android.apk` / `March7thAssistant_full_android.apk`），把 APK 传到对应 tag 的 Release 即可生效。

打开 App 后按「权限引导」完成授权，再按 [安卓版使用教程](https://m7a.top/docs/#/assets/docs/Android) 配置任务。

### 授权服务：用你自己的 Zako 仓库
「权限引导」里的在线安装已经从上游 Shizuku 发布页换成 **[whr0115/Shizuku-Zako](https://github.com/whr0115/Shizuku-Zako)**，点一次会**先检查更新再下载**最新版：读 `ci-output` 分支最新提交号与本地缓存比对，相同直接复用已下载的安装包，不同才下约 43 MB 的新包；查不到版本也会直接下当前最新版。下载源优先 `raw.githubusercontent.com`，失败自动换备用地址。安装包落到已有的 `shizuku-install/` 缓存目录，用现有 FileProvider 安装，不新增权限。

> 该仓库当前实际是 **AxManager / Axeron 管理器**（包名 `frb.axeron.manager`），不是原版 Shizuku；它兼容 Shizuku API，所以小助手可以直接借它的权限。小助手已把这个包名加进识别列表和 `AndroidManifest.xml` 的 `<queries>`。

**怎么用（这东西功能比较多）**：装好打开 Zako → 主页选「无线调试」→ 它自动等 Wi‑Fi 并打开开发者选项 / USB 调试 / 无线调试 → 下拉通知栏，在它的通知输入框里填系统给的 6 位配对码 → 点「启动」看到服务运行中 → 回小助手点「重新检测并授权」。全程不用电脑。别的激活方式还有：电脑 `adb shell`、浏览器 `axmanager.app/activate`、OTG 用另一台手机、TCP 调试、已 Root 直接启动、开机自启。里面除了授权还有：主页（服务状态 / 启动方式 / 签名徽章 / 唤醒锁）、已授权程序（按应用放行、强停、权限管理）、Shell（QuickShell / axsh）、Magisk 风格插件与 WebUI、系统设置编辑器。

注意：Android 8.0+ 可用，无线调试要 Android 11+；3.0 起权限按应用签名证书绑定，撤销即失效；少数老 Shizuku 客户端仍要求「装了」原版 Shizuku 应用（不用运行）；重启后要回 Zako 再点一次「启动」。引导页有可展开的「Zako / AxManager 怎么用」写全了这些步骤。

**离线兜底**：没网或下载失败时，仍可用内置的通用 Shizuku 兼容包（Android 17 用 thedjchi 13.7.0 兼容包），按钮已明确标注为兜底，不再是默认出口。

### 同步上游 v2026.12.10（仅安卓相关）
本仓库已把上游 `moesnow/March7thAssistant` 从 v2026.12.6 到 v2026.12.10 的**安卓相关改动全部合入**：包括启动等待热路径优化、后台冻结监测与解冻抢救、电池优化前置提醒、设备端回包迟到等待、慢请求记录、游戏退出判定与跨屏熔断、Shizuku 中途停止单独识别、Android 17 旧版 Shizuku 兼容提示、启动画面缩放/模糊检测、登录网络异常与云大厅跨密度排版、安卓国际服客户端支持与按服务器隔离兑换码，以及 200+ 个安卓运行时/测试文件。冲突处保留本二改的全部功能：付费排队弹窗、Gitee 双源更新、兑换码填一次记住、免责弹窗、接管游戏、拟人随机点击、Zako 授权服务、可粘贴反馈文本等。PC 端代码与官网资源未搬入。

> 本仓库自有版本号与上游 tag 无关（当前 `v2026.12.9`，上游已到 v2026.12.10）；Release 说明里会写清，别混淆。

### 反馈发到维护者邮箱
反馈页的「发到维护者邮箱」会把已脱敏的整段日志、机型、结果、步骤与诊断写成邮件正文，收件人固定为 **wwhhrr0115@outlook.com**，交给系统邮件 App 发送。Android 不允许普通应用静默代发邮件，所以最后一步需要你在邮件 App 里点一下发送；没装邮件 App 就用「复制反馈文本」粘贴到对话里。原来的上游 `api.m7a.top` 上报通道已从界面移除。

### 本机无线调试（不用再装 Shizuku）

「权限引导 → 本机无线调试」这一档由小助手**自己**完成 Android 11+ 的无线调试激活，不安装、不依赖第二个应用，也不需要电脑和数据线：

1. 连上 Wi-Fi，打开系统「开发者选项 → 无线调试」
2. 点「使用配对码配对设备」，记下系统显示的 6 位数字
3. **不要返回应用**：直接下拉通知栏，小助手那条「在这里输入配对码」通知会自动弹出来覆盖在设置页上方，把 6 位数字填进去，点旁边的「确定」

> 为什么这样设计：系统一旦收起「配对码」弹窗，那个码就作废了。所以配对码输入框放在常驻通知里（和 Shizuku 一样），而不是放在应用界面里。配对成功后通知变成「已连接，点这里返回小助手」，点它回到应用即可。

小助手会通过 mDNS 找到本机的配对端口与连接端口，用内置 SPAKE2 完成配对，再经 adbd 以 shell 身份拉起设备端服务，之后直接连 `127.0.0.1:27333`。配对码由你本人从系统弹窗读出后填入，小助手不读取系统弹窗内容。

系统边界：Android 不允许普通应用自己给自己 shell 权限，所以「打开无线调试开关」和「读出配对码」这两步必须由你完成，其余全部在 App 内。手机重启后 adbd 会停掉服务，回到引导页重新输一次配对码即可。Android 10 及以下没有无线调试，请改用 Shizuku 或命令直连。

> 配对协议层来自本仓库作者自己的 [Shizuku-Zako](https://github.com/whr0115/Shizuku-Zako) `adb/` 模块（BoringSSL SPAKE2 + ADB TLS 客户端），只保留 TCP 路径，删掉了 OTG/USB 与第三方服务依赖。真机配对成功率取决于系统版本与厂商 ROM，首次使用请按引导页提示操作；失败时仍可切回 Shizuku 或命令直连，不影响其它功能。

### 修复记录
- 开启「仅 Wi-Fi 检查更新」后冷启动崩溃（`SecurityException: ConnectivityService ... ACCESS_NETWORK_STATE`）：Manifest 补声明 `android.permission.ACCESS_NETWORK_STATE`，`onWifi()` 再加一层兜底，读不到网络状态时只跳过自动检查，不再崩启动流程；手动检查不受影响。

---

## 反馈与贡献

- 二改版本的问题请发在**本仓库** [Issues](https://github.com/whr0115/March7thAssistant-Android/issues)，不要去上游 Issue 区打扰原作者。
- 欢迎 [PR](https://github.com/whr0115/March7thAssistant-Android/pulls)，但请只改安卓端；`AGENTS.md` 里有上游沿用的 Code Review 约定可参考。
- 如果觉得好用，欢迎 Star 本仓库；更请支持 [上游原项目](https://github.com/moesnow/March7thAssistant)。

---

## 许可与致谢

- 许可沿用仓库内 `LICENSE`；本二改不改变上游许可，也不代表上游立场。
### 反馈怎么给到二改维护者
- **默认走「复制反馈文本」**：反馈页最上面的按钮把本轮日志、手机信息、结果、步骤、诊断尾部整理成一段已脱敏的纯文本，点一下进剪贴板，直接粘贴到对话里就能修，不用压缩包。
- 也可「保存 .txt」拿单个文件，或「保存 zip / 分享 zip」拿带截图（UID 已遮挡）的完整包。
- **「上报上游（原项目）」是次要选项**：仍走上游 `api.m7a.top` 通道并换回编号，那条通道不属于本二改，本仓库的问题它收不到。界面已明确标注，别点错。
- 隐私：复制的文本只进剪贴板，不自动上传；只有主动点「上报上游」才会联网发送。

- 基于 [moesnow/March7thAssistant](https://github.com/moesnow/March7thAssistant) v2026.12.6，感谢上游及所有运行时依赖的维护者与贡献者；依赖清单见 `requirements.txt` / `pyproject.toml`。
- 上游社区：[QQ群](https://qm.qq.com/q/C3IryUWCQw) ｜ [Telegram](https://t.me/+ZgH5zpvFS8o0NGI1) ｜ [哔哩哔哩](https://space.bilibili.com/3706960664857075)（均为上游渠道，不是本二改的维护渠道）
