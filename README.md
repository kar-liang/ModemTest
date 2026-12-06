# ModemTest

面向芯片 modem 测试的 Android 日常工具：**自动拨号**、**双卡轮流拨打**、**到点自动挂断**，
以及 **网络自动化测试**（飞行模式 / WLAN / 蓝牙 / 搜网 / SIM 停用 / 制式切换）。
无需 root，普通应用权限即可运行。

- 包名：`com.example.modemtest`
- minSdk 26（Android 8.0）/ targetSdk 30（Android 11）
- 已验证可运行：Android 8 ~ 14（v2.8 真机验证）；v3.2 / v3.3 在 Android 16 / 17 / SuperLead CHAL1X 上完整跑通
- v3.0 为 Material 3 Expressive 界面重做 + 移除 ping 模块
- v3.1 起所有输入自动落盘（退出/切后台即保存，重启自动恢复）
- v3.2 新增网络自动化测试，不需要电脑、不需要 adb、不需要插线
- v3.3 增 WLAN / 蓝牙开关测试（蓝牙真机通过；WLAN 在 v3.4 改走快捷设置面板后也跑通）

---

## ⚠️ 关于本项目：全程由 AI 开发

**这个仓库的每一行代码、每一份脚本、这份 README，全部由 AI 编写。**

| 角色 | 谁 |
|---|---|
| 需求方 / 验收 | 人（提出功能需求、真机测试、反馈问题） |
| 设计 / 编码 / 构建 / 调试 | AI Agent（Hermes，跑在本地 NAS 上的容器里） |

人没有手写过一行 Java、没开过 Android Studio、没敲过一条构建命令。
迭代过程是「提需求 → AI 改代码 → 出 APK → 真机试 → 再提需求」的循环，
共 8 个版本（v1.6 → v2.8）在一天内完成。

**为什么写这段**：这个项目是「AI 能不能独立完成一个真实工程」的一个样本 ——
包括一开始踩的坑（SDK 下载被墙、`resources.arsc` 对齐、`javac -source 8` 不认 lambda）
都是 AI 自己查出来、自己修的。把它标出来，是因为诚实比好看重要。

提交记录里的 `Blackstone <blackstone@local>` 就是那个 AI Agent 的身份。

---

## 下载

成品 APK 见右侧 [Releases](https://github.com/kar-liang/ModemTest/releases)，
或直接取仓库内 [`releases/`](releases/) 目录。

---

## 功能

### 1. 自动拨号

拨号模式三选一（互斥）：

| 模式 | 行为 |
|---|---|
| 单号 | 只用号码1，走默认卡，拨 N 通 |
| 轮流 | 号码1 → 号码2 交替，各 N 通，共 2N 通 |
| 双卡 | SIM1 拨号码1、SIM2 拨号码2，ABAB 轮转，各 N 通 |

| 能力 | 说明 |
|---|---|
| 自定义次数 / 通话时长 / 间隔 | 拨号 → 通话 N 秒 → 挂断 → 间隔 N 秒 → 下一通 |
| 到点自动挂断 | `endCall()` → 无障碍点击（两级兜底） |
| 进度显示 | 底部显示「第 k 通进行中」+ 已完成 / 总通数 + 进度条 |
| 配置记忆 | 号码、参数、模式、自动挂断开关全部自动保存，**退出/切后台即存**，下次打开原样恢复 |

**自动挂断依赖无障碍服务**：首次使用点右上角「无障碍 未开」药丸开启
`ModemTest 自动挂断`。Android 9 上 `endCall()` 通常直接可用；Android 10+
多数需要无障碍兜底。

> **v3.0 起移除 ping 模块**：该功能与拨号测试无耦合，且需要
> `INTERNET` / `ACCESS_NETWORK_STATE` 两条权限；去掉后权限从 8 条降到 6 条，
> 装机时的权限弹窗更少。需要 ping 的用 `adb shell ping` 或任何测速 App 更好使。

---

## 网络自动化测试（v3.2 / v3.3 增 WLAN·蓝牙，v3.4 修 WLAN 通路）

主界面点「网络测试」进入。功能等价于 PC 端的 `AndroidNetTest`，但全部跑在设备内——
原来靠电脑 `adb shell uiautomator dump + input tap` 干的活，改成无障碍服务直接读控件树、
`dispatchGesture` 注入点击。**不插线、不装 adb、不需要 root。**

### 测试项

| 项 | 做什么 | 判据 |
|---|---|---|
| 飞行模式开关 | 开 → 保持 N 秒 → 关 → 保持 N 秒 | `Settings.Global.airplane_mode_on` |
| WLAN 开关（v3.4） | 下拉快捷设置 → 点 WLAN 磁贴 → 互联网面板里点 Switch，开 → 保持 → 关 → 保持，测完还原 | `WifiManager.isWifiEnabled()` |
| 蓝牙开关（v3.3） | 设置 → 已连接的设备 → 连接偏好设置 → 蓝牙 → 开关 | `BluetoothAdapter.isEnabled()` |
| 搜网 | 关掉「自动选择网络」，等运营商列表出来 | 列表非空；记录耗时与运营商个数 |
| SIM 停用 / 启用 | 点开关 → 确认弹窗 → 走完启用引导 → 等 SIM 就绪 | `TelephonyManager.getSimState()` |
| 首选网络类型 | 逐项切 5G / LTE / 3G / 2G，切完回读校验 | 详情页回显值 |

WLAN / 蓝牙默认不勾选（会在设置页之间跳转，测完自动还原用户原来的开关状态）。

参数：总轮数、项间间隔、搜网超时、飞行模式开关保持时间、被测卡（双卡 / SIM1 / SIM2）、
只在勾选的制式之间切换。全部自动保存。

结果写 JSON 到 `Android/data/com.example.modemtest/files/reports/`，含每步耗时、结果、
失败原因、运营商列表与参数快照。界面「打开报告目录」直达。

### WLAN 走「快捷设置 → 互联网面板」（v3.4 真机跑通）

v3.3 曾把 WLAN 判成「本机不支持」，那是**找错了门**。真正能走的路是
Android 12+ 的快捷设置「互联网」面板（`InternetPanel`），不是 `WifiSettingsActivity`：

- `Settings$WifiSettingsActivity` 对无障碍服务返回**空窗口根节点**：`getWindows()` 能看到窗口、
  `isActive=true`，但 `getRoot()` 是 null，一个控件都读不到（`uiautomator` 能读，因为它走 shell 的 UiAutomation）。
- **互联网面板是可读的**。它和快捷设置面板都是 `TYPE_SYSTEM` 窗口，而 v3.3 的
  `A11y.roots()` 主动把系统窗口全过滤掉了（为了避开状态栏里「5G」字样污染制式判断），
  所以 `hasText("WLAN")` 永远为 false —— **能力没问题，是读取范围被自己关掉了**。
- 面板里的开关 `wifi_toggle` 是 `clickable=true` 的 `Switch`，`ACTION_CLICK` 直接生效，
  **不需要手势注入**，绕开了此前 `dispatchGesture` 在这类窗口上的不确定性。

v3.4 的做法：`performGlobalAction(QUICK_SETTINGS)` 拉下快捷设置（Android 12+ 只拉开通知栏，
读不到磁贴就再补一次 `swipeDown`）→ 点 WLAN 磁贴的整块区域（左上角那一小块
`qs_tile_toggle_target` 是直接开关，整块 `qs_tile_large` 才是展开面板）→
在面板里按 `wifi_toggle` 这个 id 点 Switch。

配套改动：`A11y.roots(boolean includeSys)` / `all(boolean includeSys)` 默认行为不变
（其余测试仍不吃系统窗口），只有 WLAN 这条链路显式要求并入；面板用完用
`StatusBarManager.collapsePanels()` 收起（`EXPAND_STATUS_BAR`，normal 级权限，装完即得），
收不掉才回桌面兜底。

仍然堵死的两条路，留作参考：

- `WifiManager.setWifiEnabled()`：Android 10 起对 targetSdk ≥ Q 的普通应用直接返回 false
  （试过把 targetSdk 降到 28，这台机仍然返回 false）；`NETWORK_SETTINGS` 是
  signature|privileged，`pm grant` 报 "not a changeable permission type"。
- 磁贴左上角那个直接开关（`qs_tile_toggle_target`）：`input tap` 打上去也没反应，
  只能走「点整块 → 面板里点 Switch」这条路。

### 首次安装必须做一次（否则飞行模式走慢路径）

```bash
adb shell pm grant com.example.modemtest android.permission.WRITE_SECURE_SETTINGS
```

有这个权限：飞行模式直接写 `Settings.Global`，毫秒级完成。
没这个权限：自动退回「用无障碍点系统设置页的开关」，能用，但慢且受 ROM 干扰。

### 为什么不用「点设置页里的开关」实现飞行模式

这台 ROM（Android 16）把无障碍树裁掉了整行 Switch：一页 97 个节点里 `checkable` 为 0，
连「飞行模式」这行文字都读不到，同一屏用 `uiautomator` 却能看见。
直写 `Settings.Global` 绕开整个界面，既快又不依赖 ROM 长什么样。

### 制式能力按机型自动记录

不同测试机支持的制式不一样（CHAL1X 只有 LTE/3G/2G，没有 5G 选项）。
第一次在某机型上跑到制式选项页时，程序把真实存在的制式记到
`SharedPreferences` 的 `caps_<MODEL>` 里，界面据此把不存在的制式置灰。
换一台 5G 机器，界面自动放开 5G，**不需要改代码**。

### 已知限制

- 必须开无障碍服务；测试期间会被切到系统设置页，**不要锁屏**（页面会自动拉起，但息屏会中断）。
- 搜网耗时 100~125s，超时默认 150s，别调太低。
- 部分 ROM 的无障碍树裁得比较狠（本机就是），读不到 Switch 控件时靠「文本行 + 右侧坐标」点击兜底，
  换 ROM 可能需要微调 `A11y.clickSwitch` 里的 0.87 屏宽系数。
- 界面右上角的红色「Not Verified」水印是设备系统加的，与本应用无关。

---

不需要 Android Studio、不需要 Gradle。两条构建链，产物都是 `out/ModemTest.apk`：

### A. `build.sh` —— Linux 容器（NAS）

只要 JDK 17 + Android SDK（platform 30 + build-tools 34）。

```bash
# 1. 放好 SDK 组件（目录结构见 build.sh 顶部注释）
#    platforms/android-30/android.jar
#    build-tools/34.0.0/{aapt,d8,zipalign,apksigner}
#    debug.keystore（没有会自动生成）

# 2. 一键构建 + 对齐 + 签名 + 自校验
./build.sh
```

### B. `build-win.sh` —— Windows 本机（改完即可验）

```bash
./build-win.sh                 # 默认 platform android-35 + build-tools 35
./build-win.sh android-36      # 指定 platform 版本
```

自动定位本机 SDK（`%LOCALAPPDATA%\Android\Sdk`，可用 `SDK=` 覆盖），
要求 **build-tools ≥ 35**，原因见下方踩坑表最后一条。

两条链的全流程一致：`aapt` 打包资源 → `javac` 编译 → `d8` dex → `aapt add` 合包
→ `zipalign -p 4` → `apksigner` 签名 → `zipalign -c` + `apksigner verify` 自检。

### 构建踩坑记录（都是实测踩过的）

| 现象 | 原因 / 解法 |
|---|---|
| `INSTALL_FAILED_DEPRECATED_SDK_VERSION: ... found 0` | manifest 缺 `<uses-sdk>`，targetSdk 被当成 0 → 显式声明 `minSdkVersion=26 targetSdkVersion=30` |
| `Targeting R+ requires the resources.arsc ... uncompressed and aligned on a 4-byte boundary` | ① 必须 `zipalign -f -p 4`；② **不能用 `jar uf` 往包里加 dex**（会重写 zip 头破坏对齐），要用 `aapt add`；③ 顺序必须是**先 align 再签名** |
| `javac -source 8` 报 lambda 错误 | `-source 8` 不支持 lambda → 全部改写为匿名 `Runnable` |
| `aapt -m -J` 无资源时不建 gen 目录 | 先 `mkdir -p gen` |
| `dl.google.com` 下载 SDK 被代理断 | 改用腾讯云镜像 `https://mirrors.cloud.tencent.com/AndroidSDK/` |
| 输入框点了不弹键盘 | **ScrollView 子树里给子 View 用 `weight` 宽度，部分 ROM 会算成 0 宽** → 改成 `-1` 占满 |
| `d8` 报 `NullPointerException: String.length() ... parameter1 is null`，指向某个 `MainActivity$N.class` | build-tools **34 的 R8 8.2.2 解析不了 JDK 21 编译出的 class**（只崩在匿名类上，`javac` 侧完全无错）→ 换 build-tools **35+** 的 `d8`。v2.9 重构后匿名类比原来多得多，这个坑必然撞上 |

---

## 图标

`res/mipmap-*/ic_launcher.png` 由 `make_icon.py` 纯 Python 生成（无第三方依赖、无图片素材）：

```bash
python3 make_icon.py     # 输出 mdpi ~ xxxhdpi 五个密度
```

---

## 目录结构

```
├── AndroidManifest.xml
├── build.sh                 一键构建 · Linux 容器（含对齐/签名/自检）
├── build-win.sh             一键构建 · Windows 本机（Git Bash + 本地 SDK）
├── make_icon.py             图标生成器
├── LICENSE                  MIT
├── src/com/example/modemtest/
│   ├── MainActivity.java    业务：拨号调度 / 挂断兜底 / 双卡探测 / 权限
│   ├── UiKit.java           长相：M3 色阶 / 卡片 / pill 按钮 / Segmented / 自绘进度条
│   ├── HangupService.java   无障碍服务（挂断 + 给网络测试提供控件树）
│   ├── A11y.java            控件树操作层：找节点 / 点开关 / 滚动 / 等页面
│   ├── NetTestEngine.java   网络测试引擎：四项测试 + 报告
│   └── NetTestActivity.java 网络测试界面
├── res/
│   ├── mipmap-*/ic_launcher.png
│   ├── values/strings.xml
│   ├── values/styles.xml    深色主题（状态栏/导航栏/背景，钉死 light 标志）
│   └── xml/accessibility_config.xml
└── releases/                各版本成品 APK
```

**分工原则**：改功能只碰 `MainActivity`，改配色 / 间距 / 控件样式只碰 `UiKit`。
`MainActivity` 里不允许出现任何色值 —— 出现即说明职责漏了。

### 为什么两个组件是自绘的

M3 的 Segmented Button 和圆角进度条在 AOSP 里没有可直接用的实现（`SegmentedButton`
属 Material Components 库，本工程不引第三方依赖；`ProgressBar` 的 drawable 换不掉圆角）。
所以 `UiKit` 里手写了 `Segmented` 和 `M3Progress`：前者用三个 `TextView` + 逐段圆角拼，
后者直接 `Canvas.drawRoundRect`。

`M3Switch` 同理 —— 系统 `Switch` 的 `setTrackTintList` 在部分 ROM / API 26 上不生效，
实测只剩一个孤零零的圆点、看不到轨道，只能自绘。

---

## 已知限制

- **WLAN 开关需要「互联网」面板**（Android 12+）。CHAL1X / Android 17 已真机跑通；
  更老的 ROM 没有这个面板，会退回「探不到就报不可用」，不会卡住。
- **不能自动切换网络模式**（NR/LTE/WCDMA/GSM）。普通应用无 root、无系统签名时三条路
  （carrier 特权 / `WRITE_SECURE_SETTINGS` 被 MDM 改回 / `MODIFY_PHONE_STATE`）全堵死，
  只能跳系统 SIM 设置页让手动人改。该功能已从代码中移除。
- 部分厂商 ROM 会拦 `getActiveSubscriptionInfoList()`（双卡枚举），导致识别不到 SIM。
  点「刷新卡」重试，或检查应用权限里的电话/定位权限。
- 挂断依赖无障碍服务；若被系统杀掉需重新开启。
- **拨号会切到系统通话界面**（`ACTION_CALL` 的固有行为），应用被推到后台。若系统在此期间
  回收了 Activity，回到应用时进度会重置为「待开始」—— 通话本身不受影响。长测时建议
  关掉「自动跳转通话界面」或用免提，让界面留在前台。

---

## 版本

| 版本 | 变更 |
|---|---|
| **v3.5** | **修收尾不回前台 + 蓝牙入口写死**：跑完最后一步时前台还停在系统设置页，`onFinished` 的结果和 toast 用户都看不见，看起来跟卡死一样（v3.4 记的「挂在蓝牙项」就是这么误判的）→ 新增 `comeBackToFront()`，`moveTaskToFront` 优先、`startActivity` 兜底，权限 +1（`REORDER_TASKS`，normal 级）；`openBtPage()` 从「首屏必须是已连接的设备」改成三级瀑布（开关在首屏 → 点「蓝牙」行 → 再下钻「连接偏好设置」），不再被上一轮留下的页面状态打断。CHAL1X / Android 17 三种起始页面状态各跑一轮，全 3/3 |
| **v3.4** | **WLAN 改走快捷设置「互联网」面板**：不再找 `WifiSettingsActivity`（该页对无障碍返回空根节点），改为下拉快捷设置 → 点 WLAN 磁贴 → 面板内点 `wifi_toggle` Switch；`A11y` 增 `roots(boolean)/all(boolean)` 按需并入 `TYPE_SYSTEM` 窗口（默认行为不变，避免状态栏「5G」污染制式判断）、`findByViewId`、`collapsePanel`（反射 `StatusBarManager.collapsePanels`）；面板用完自动收起；报告里的 `version` 改读 Manifest（原先硬编码 `"3.2"`，v3.3 的报告也标着 3.2）；权限 +1（`EXPAND_STATUS_BAR`，normal 级）。CHAL1X / Android 17 实测开启=OK、关闭=OK |
| **v3.3** | **新增 WLAN / 蓝牙开关测试**：WLAN 走设置页开关（本机 ROM 读不到，已能识别并明确报「本机不支持」）；蓝牙走「已连接的设备 → 连接偏好设置 → 蓝牙 → 启用蓝牙」三层下钻，真机通过；两项测完自动还原用户原来的开关状态；权限 +3（ACCESS_WIFI_STATE / CHANGE_WIFI_STATE / BLUETOOTH 系列）；`A11y.diag()` 便于排查「页面上有、程序读不到」 |
| **v3.2** | **网络自动化测试**：新增 `A11y`（控件树操作）/`NetTestEngine`（四项测试）/`NetTestActivity`（界面）；飞行模式直写 Settings（需 adb grant，无权限自动降级为点界面）；制式能力按机型自动记录并过滤；权限 6 → 7 条（+ WRITE_SECURE_SETTINGS） |
| **v3.1** | **配置自动保存**：`onPause` 时落盘全部输入（原来只在点「开始」时存，填完直接退出就丢了）；参数改存字符串、保留原样输入；启动时在日志里回显「已载入上次配置」；兼容 v3.0 及更早存的整型数据 |
| **v3.0** | **Material 3 Expressive 界面 + 移除 ping**：pill 按钮 / 24dp 卡片 / 三段互斥模式选择器 / 底部固定操作栏；自绘 `Segmented`、`M3Progress`、`M3Switch`；拨号模式从两个可同时勾选的 CheckBox 改为互斥选择（原组合「轮流+双卡」是非法态）；权限 8 → 6 条 |
| v2.9 | UI 重构：代码拆成 `UiKit` + `MainActivity`；五大分区改卡片；状态栏同色；电话/数字键盘；拨号进度条、无障碍状态灯；日志可清空 / 复制 |
| v2.8 | 深色 UI；按钮按压/禁用态 + 震动反馈；应用图标；整页可滚动 |
| v2.7 | 按钮点击反馈与状态互斥 |
| v2.6 | 修 ScrollView 下 weight=0 宽导致输入框点不到 |
| v2.0 | 移除「切换网络模式」 |
| v1.6 | 双卡绑定轮流（SIM1→号码1、SIM2→号码2） |

---

## License

[MIT](LICENSE)
