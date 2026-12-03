# ModemTest

面向芯片 modem 测试的 Android 日常工具：**自动拨号**、**双卡轮流拨打**、**到点自动挂断**。
无需 root，普通应用权限即可运行。

- 包名：`com.example.modemtest`
- minSdk 26（Android 8.0）/ targetSdk 30（Android 11）
- 已验证可运行：Android 8 ~ 14（v2.8 真机验证）
- v3.0 为 Material 3 Expressive 界面重做 + 移除 ping 模块：**已完成编译与模拟器（android-15）验收，尚未真机回归**
- v3.1 起所有输入自动落盘（退出/切后台即保存，重启自动恢复）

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

## 构建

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
│   └── HangupService.java   无障碍挂断服务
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
