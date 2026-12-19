# 微信通话自动回复（LSPosed 模块）

当微信来电（语音 / 视频）**未接听到**或**被我方拒接**时，自动发送一条可自定义的回复文案。

- **适配版本**：微信 **8.0.80**（`com.tencent.mm`，versionCode 3220）
- **运行环境**：Android 10+（minSdk 29），LSPosed 2.x（libxposed 现代 API 102；已在 Android 17 + LSPosed 2.2.3 上实测通过）
- **工作方式**：单人通话的回复直接私聊发给来电人；群聊通话的回复发到对应群会话，**不 @ 人**

## 功能

- 覆盖 4 类场景：语音 / 视频 × **未接听** / **我拒接**
- **默认文案** + **分场景自定义文案**（开启分场景后，留空的场景自动回退默认文案）
- **延迟发送**：0–120 秒可调，从通话结束/拒接时刻起算
- **群聊回复开关**：可单独关闭群聊来电的自动回复
- 同一通来电只回复一次（按会话 + roomId 去重，10 分钟窗口）
- 设置页会显示模块是否已被微信进程读取（「已生效」状态）

## 安装

1. 到 [Releases](releases) 下载最新 APK（或直接安装仓库中的 `dist/WeChatCallAutoReply-1.4.apk`）。
2. 安装后打开 LSPosed 管理器 → 模块 → 确认「**微信通话自动回复**」的模块开关与顶部总开关都已开启。
3. 在「作用域」中只勾选 **微信**（`com.tencent.mm`），不要勾选微信的子进程。
4. **强制停止微信**，再重新打开微信（让模块注入主进程并安装 Hook）。
5. 打开「微信通话自动回复」App，编辑文案 / 延迟后点「保存设置」。完成一次来电测试后回到设置页可看到「模块已生效」状态。

> Release 里的 APK 使用 Android debug 签名，方便直接侧载 / 覆盖升级；自行编译得到的 APK 签名不同，需要先卸载旧版再安装。

## 设置项

| 设置项 | 说明 |
| --- | --- |
| 启用自动回复 | 总开关 |
| 默认回复文案 | 未开启分场景自定义时统一使用的文案；开启后作为空场景的回退文案 |
| 分场景自定义 | 开启后，4 个场景可以分别填写文案 |
| ├ 语音来电 · 未接听 | 场景 1 |
| ├ 视频来电 · 未接听 | 场景 2 |
| ├ 语音来电 · 我拒接 | 场景 3 |
| └ 视频来电 · 我拒接 | 场景 4 |
| 延迟发送（秒） | 0–120，默认 5 秒 |
| 群聊电话也在群里回复 | 关闭后群聊来电不自动回复 |

**未接听**包含：响铃超时无人接听、来电方在响铃期间取消。
**我拒接**包含：在来电界面 / 通知栏 / 快捷方式上拒绝来电。

## 工作原理

### 1. 事件监听：VoIPMP 通话消息回调

微信 8.0.80 的通话（含单人、群聊）在结束时都会由 native 层回调

```
nx5.n3.Ji(String toUser, boolean caller, int roomType, long timeInSec,
          long inviteId, long roomId, int msgType)
```

向会话写入通话气泡消息（消息类型 50）。模块 Hook 了这个方法，参数含义（由 `ZIDL_DVO6HrxwB.ZIDL_DCV` 的 JNI 日志与 `qx5.c` 的文案表确认）：

| 参数 | 含义 |
| --- | --- |
| `toUser` | 会话 id：好友 `wxid_xxx`（单人）或 `xxx@chatroom`（群聊） |
| `caller` | `true` 本机是主叫（我打出去的）；`false` 本机是来电方 |
| `roomType` | `1` = 视频通话，`2` = 语音通话 |
| `msgType` | 来电方的结束状态，见下表 |

| `msgType` | 文案 | 判定 |
| --- | --- | --- |
| 3 | 已拒绝 | 我拒接 |
| 4 | 未应答 | 未接听 |
| 2 | 忙线未接听 | 未接听 |
| 5 | 对方已取消 | 未接听 |
| 1 | 已取消 | 未接听 |
| 8 | 对方无应答 | 未接听 |
| 6 / 7 / 9 / 10 / 13~17 | 对方忙线中 / 对方已拒绝 / 对方不支持 / 已在其他设备接听 / 时长 / 已结束 / 中断 | 忽略 |

`caller == true`（出呼）与其它类型一律忽略：只对「别人打进来、我没接到或我拒接」的通话回复，不会对别人的拒接 / 取消做任何回应。

`plugin.voip.model` 的旧版来电链路（`c0.A()` / `c0.B(int, pb7)` / `n.v(int)`）在 8.0.80 上实测不再被调用，代码里仅作为兼容兜底保留。

### 2. 发送回复

复用微信自身的文本发送管线（与微信 UI 内发文字消息完全一致）：

```
q61.t1.a(toUser)                  // 构造 q61.s1
s1.g(toUser)                      // 会话 id
s1.e(text)                        // 文案
s1.h(w41.e2.C(toUser))            // 消息类型
s1.f = 0; s1.i = 5;               // 发送场景标识
q61.u1.a(toUser) ? s1.b()         // PPC 协程发送
                 : s1.a().a()     // 同步发送（失败回退 s1.b()）
```

群聊的 `toUser` 就是 `xxx@chatroom`，发送的是普通文本消息，**不会 @ 任何人**。延迟发送与去重在模块自建的 `HandlerThread` 中完成，不阻塞微信主线程。

### 3. 读取设置

模块 App 通过只读 `ContentProvider`（`content://com.autoreceieve.wxreply.settings/config`）暴露设置 JSON；微信进程内使用微信自己的 Application Context 读取（`com.tencent.mm.sdk.platformtools.x2.a`，失败时退回反射 `ActivityThread`）。每次读取都会刷新设置页的「最近读取时间」，用于显示「模块已生效」。

**不要求设置页 App 留在后台**：HyperOS / MIUI 会拦截微信在后台拉起其他 App 的 `ContentProvider`（日志中表现为 `WakePathChecker` / `security reject start` / `Failed to find provider info`），导致配置读取失败并回退到内置默认文案。为此设置页每次打开或保存时会把同一份配置同步到多条离线通道，微信侧按 `ts`（保存时间）取最新的一份：

| 通道 | 写入方 | 读取方 | 说明 |
| --- | --- | --- | --- |
| ContentProvider | 设置页 App | 微信 | 设置页进程存活时优先，并刷新「最近读取时间」 |
| 共享图片 | 设置页 App 写入 MediaStore | 微信（相册权限） | 1×1 PNG `Pictures/WxCallReply/wxreply_cfg.png`，JSON 放在 `iTXt` 块（keyword `wxreply`）；无需额外权限 |
| Settings.System | 设置页 App（需「修改系统设置」授权） | 微信 | 自定义键 `wxreply_cfg_v1`，未授权时自动跳过 |
| 微信本地缓存 | 微信进程 | 微信进程 | 上次成功读取的副本，落在微信 `files/wxreply/wxreply_cfg_cache.json`，作为最后兜底 |

四条通道都读不到时才使用内置默认文案。因此在设置页改完并点「保存设置」后，可以把设置页 App 从最近任务划掉，微信仍能读到你的自定义文案。

### 4. 模块声明（libxposed API 102）

```
META-INF/xposed/java_init.list   -> com.autoreceieve.wxreply.XposedInit
META-INF/xposed/module.prop      -> minApiVersion=101 / targetApiVersion=102 / staticScope=false
META-INF/xposed/scope.list       -> com.tencent.mm
```

入口 `XposedInit` 继承 `io.github.libxposed.api.XposedModule`，在 `onPackageReady` 中拿到微信 ClassLoader 后安装 Hook。旧版 `assets/xposed_init` / `xposedmodule` meta-data 写法在 LSPosed 2.2.x（Android 16/17）上会静默不加载，故不再使用。

## 日志与排查

模块日志同时输出到三个地方（任意一处看到 `WxCallReply` 即说明模块已加载）：

1. LSPosed 管理器 → 日志（现代 API 走模块日志，过滤 `WxCallReply`）
2. `adb logcat -s WxCallReply`
3. 文件：`/sdcard/Android/data/com.tencent.mm/files/wxreply/log.txt`（外部目录不可写时退回微信内部 `files/wxreply/log.txt`）
   注：Android 11+ 文件管理器无法直接访问 `Android/data`，请用 adb 或 MT 管理器等带权限的工具查看。

正常加载后的日志顺序：

```
module loaded proc=com.tencent.mm api=102 framework=LSPosed ...
packageReady pkg=com.tencent.mm proc=com.tencent.mm first=true
install start: loader=... dataDir=...
hooked com.tencent.mm.plugin.voip.model.c0.A x1
hooked com.tencent.mm.plugin.voip.model.c0.B x1
hooked com.tencent.mm.plugin.voip.model.n.v x1
hooked nx5.n3.Ji x1
hooks installed on WeChat 8.0.80
```

来电结束时：

```
1v1 call msg: to=wxid_xxx caller=false video=false roomType=2 timeInSec=0 inviteId=... roomId=... msgType=3
schedule reply in 5s -> wxid_xxx : 我现在不方便接听，稍后回复你。
sync send result=true to wxid_xxx
```

排查清单：

- LSPosed 模块页里本模块的**单个开关**与顶部总开关都已打开，且只勾选了微信（无分身 / 多开）；
- 改设置或升级模块后要**强停微信**再打开（不是划掉后台卡片）；
- 日志里只有 `module loaded` 没有 `hooks installed`：多半是微信版本不是 8.0.80；
- 日志里出现 `call msg:` 但没出现 `schedule reply`：看 `caller` / `msgType` 是否落到了忽略集合，可提 Issue 附上该行日志。

## 已知限制与风险

- **仅适配微信 8.0.80**。微信升级后混淆类名 / 方法名可能变化，需要重新分析新版 APK 并更新 Hook 点。
- 通过反射调用微信内部混淆类属于非官方修改，**存在触发微信风控 / 账号限制的风险**，请自行评估并承担。
- 依赖来电结束时 native 层一定回调 `Ji`；若某类通话（例如被系统拦截的来电、多设备同时在线等）不产生该回调，则该次不会触发回复。
- 回复内容以当前登录账号的身份发送，请勿用于骚扰或任何违规用途。

## 自行构建

环境：JDK 17、Android SDK（platform `android-34`、build-tools `34.0.0`）、Gradle 8.7+（AGP 8.5.2）。
唯一依赖是 `compileOnly 'io.github.libxposed:api:102.0.0'`（来自 Maven Central，仅编译期使用，不打进 APK）。

```bash
# 方式一：命令行（在工程目录下）
./gradlew assembleRelease          # 若已用 Android Studio 生成 wrapper
gradle assembleRelease             # 或使用本机安装的 Gradle 8.7+

# 产物
app/build/outputs/apk/release/app-release.apk
```

方式二：用 Android Studio 直接打开本目录的 `WeChatCallAutoReply` 工程，Sync 后 Build → Generate Signed Bundle / APK。
`local.properties` 中的 `sdk.dir` 需指向本机 Android SDK；`app/build.gradle` 的 release 签名当前指向 `~/.android/debug.keystore`，发布正式版请替换为自己的 keystore。

## 版本记录

- **1.4**：修复把设置页 App 从后台划掉后，微信读不到配置而回退默认文案（「我现在不方便接听，稍后回复你。」+ 5 秒延迟）的问题。HyperOS 会拦截微信唤起设置页 `ContentProvider`；新增离线配置通道（共享图片 PNG / Settings.System / 微信本地缓存），按保存时间取最新，设置页打开或保存时自动同步，无需保持 App 在后台。
- **1.3**：实测发现微信 8.0.80 的单人 / 群聊通话结束事件统一走 VoIPMP 的 `nx5.n3.Ji` 回调（`caller=false` 为来电方，`msgType=3` 为拒接，`1/2/4/5/8` 为未接）；改为由该回调统一触发，修复来电事件被误过滤的问题。实测语音/视频的未接听与拒接均可自动回复。
- 1.2：从旧式 Xposed API 82 迁移到 libxposed 现代 API 102（修复在 LSPosed 2.2.x / Android 16+ 上模块静默不加载、无日志的问题）。
- 1.1：旧式 API 的 release 单 dex 诊断版。
- 1.0：首个旧式 API 版本（已废弃）。

## License

[MIT](LICENSE)

本项目仅供学习与技术交流。使用本模块产生的一切后果（包括但不限于账号风险、消息误发）由使用者自行承担。
