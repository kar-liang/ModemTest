# HANDOVER —— 换机器继续开发

当前版本 **v3.5**（网络自动化测试已完成并在真机验证；CHAL1X / Android 17 / SDK 37 已适配。
v3.4 把 WLAN 改走快捷设置「互联网」面板跑通；v3.5 修了两个收尾缺陷 ——
跑完不回前台（看着像卡死）、蓝牙入口写死「首屏必须是已连接的设备」，见第 5 节）。
本文档只讲「换一台电脑怎么立刻接着干」，功能说明见 README。

---

## 1. 五分钟跑起来

### 前置

| 项 | 要求 | 备注 |
|---|---|---|
| JDK | **17+，推荐 21** | `java -version` 能出 21 即可 |
| Android SDK | platform **android-35** + build-tools **35.0.0**（≥35） | 不能用 build-tools 34，见下 |
| Shell | Git Bash（Windows）或任意 sh | `build-win.sh` 是 POSIX 脚本 |

SDK 默认找 `%LOCALAPPDATA%\Android\Sdk`（即 `C:/Users/<你>/AppData/Local/Android/Sdk`）。
装在别处就设环境变量：`SDK=/d/android-sdk sh build-win.sh`

### 构建

```bash
cd ModemTest
./build-win.sh              # 产物 out/ModemTest.apk
./build-win.sh android-36   # 指定 platform 版本
```

脚本会依次做：aapt 打包资源 → javac → d8 → aapt add 合包 → zipalign -p 4 →
apksigner 签名 → 自校验。**任何一步失败都会停在原地并打印原因**。

### 装到设备

```bash
adb install -r out/ModemTest.apk

# 装完必做：飞行模式直写系统设置靠这个权限
adb shell pm grant com.example.modemtest android.permission.WRITE_SECURE_SETTINGS

# 开无障碍（搜网 / SIM / 制式三项需要），正式使用时也可以在系统设置里手动开
adb shell "settings put secure enabled_accessibility_services com.example.modemtest/com.example.modemtest.HangupService; settings put secure accessibility_enabled 1"
```

**⚠️ 每次重新 install 之后，系统都会撤掉无障碍授权**，必须重跑上面第三条。
这是 Android 的安全机制（包变了 = 授权失效），不是 bug。

---

## 2. 签名证书

`debug.keystore` **已经放进项目根目录**，`build-win.sh` 优先读它。

**别删、别重新生成**。换了证书，设备上已有的版本就装不上（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`），
只能卸载重装，配置全丢。

它被 `.gitignore` 排除，所以只存在于这个压缩包里 —— 从仓库 clone 是拿不到的。

---

## 3. 代码地图

```
src/com/example/modemtest/
├── MainActivity.java     拨号：调度 / 挂断兜底 / 双卡探测
├── UiKit.java            全部样式：M3 色阶 / 卡片 / pill / Segmented / 自绘进度条与开关
├── HangupService.java    唯一的无障碍服务（挂断 + 给网络测试提供控件树）
├── A11y.java             控件树操作层：找文本 / 点开关 / 手势滚动 / 等页面
├── NetTestEngine.java    四项测试的流程与判定 + JSON 报告
└── NetTestActivity.java  网络测试界面（参数 / 勾选 / 日志 / 进度）
```

**改界面只碰 `UiKit` 和 `NetTestActivity` 的 build\* 方法；改流程只碰 `NetTestEngine`。**
`MainActivity` 里不允许出现色值，出现即说明职责漏了。

构建链：`build.sh`（NAS 容器）+ `build-win.sh`（Windows 本机），产物都是 `out/ModemTest.apk`。

---

## 4. 联网推送（重要）

这台机器的网络环境**只放行 `api.github.com`，`git push` 会被代理拦**（返回 502 或
`schannel: server closed abruptly`）。所以提交是走 REST API 推的，导致：

**远端 main 的 SHA 与本地不同（内容一致）。** 表现：下次 `git push` 报 non-fast-forward。

### 网络正常时先对齐

```bash
git fetch origin && git reset --hard origin/main
```

### 仍然只通 API 时用脚本

```bash
python tools/push_api.py
```

它会读本地 HEAD 的完整 tree，逐个上传 blob，创建 commit（parent = 远端当前 main），
再把 `refs/heads/main` 指过去。SHA 会和本地不同，但内容完全一致。

脚本里的 `CWD` 现在是**从自身位置推导**的（`tools/` 的上一级），换机器不用再改。
以前那行写死了某台机器的绝对路径，换机器第一步就崩。

---

## 5. 真机调过的坑（CHAL1X / Android 16 / 17 / SDK 36 / 37）

这台 ROM 的无障碍树裁得很狠，下面每条都是实测踩出来的，改代码前先看：

| 现象 | 原因 / 解法 |
|---|---|
| 设置页 97 个节点里 `checkable` 为 0，连「飞行模式」这行文字都读不到 | ROM 裁剪了整行 Switch。飞行模式改走 `Settings.Global` 直写；其他开关用「文本行 + 右侧 0.87 屏宽」坐标点击兜底 |
| 同一屏 `uiautomator` 能看见、无障碍看不见 | 两个通道拿到的树不一样，不要用 uiautomator 的 dump 结果反推无障碍行为 |
| `isVisibleToUser()` 对部分 TextView 返回 false | `A11y.visible()` 改成「有尺寸 + 落在屏幕内」几何兜底 |
| 点设置首页「网络和互联网」进的是另一套布局，没有飞行模式 | 改用 `ACTION_AIRPLANE_MODE_SETTINGS` 打开 Internet 面板 |
| 合并所有窗口后「切到 5G」假成功 | 状态栏的「5G」被当成了制式值 → 只取 `isActive` 的 APPLICATION 窗口 |
| SIM 停用点了没反应 | 确认弹窗按钮叫**「关闭」**不是「停用」（弹窗文案：要停用XXX吗？/ 取消 / 关闭） |
| 制式选项页判断失效 | 选项页标题也叫「首选网络类型」，判据改成「同时出现多个制式文本」 |
| 页面滚不动 | recycler 的 `ACTION_SCROLL_FORWARD` 返回 true 但不动 → 手势滑动优先 |
| 重装后 `A11y.ready()` 为 false | 系统撤销了无障碍授权，见第 1 节 |
| WLAN 页（`Settings$WifiSettingsActivity`）读不到任何控件 | 该页对无障碍服务返回**空窗口根节点**（`getWindows()` 有窗口、`isActive=true`，`getRoot()=null`）；uiautomator 能读是因为它走 shell 的 UiAutomation。`A11y.diag()` 可直接看到 `root=false`。此路不通 |
| `WifiManager.setWifiEnabled()` 恒返回 false | Android 10 起对 targetSdk ≥ Q 的普通应用一律拒绝；把 targetSdk 降到 28 在这台机仍然 false；`NETWORK_SETTINGS` 是 signature\|privileged，`pm grant` 报 "not a changeable permission type" |
| 快捷设置里能读到 WLAN 磁贴但点不动 | **v3.4 已解决**。真正的原因是两层的：① 磁贴左上角 `qs_tile_toggle_target` 那一小块是「直接开关」，`ACTION_CLICK`/`dispatchGesture`/`input tap` 都对它无效；要打的是整块 `qs_tile_large`，按下去展开「互联网」面板。② 面板里的 `wifi_toggle` 是 `clickable=true` 的 Switch，`ACTION_CLICK` 一次就生效，根本不需要注入手势 |
| 展开快捷设置后 `hasText("WLAN")` 仍为 false | `A11y.roots()` 为避开状态栏「5G」污染，把 `TYPE_SYSTEM` 窗口全过滤了 —— 而快捷设置和互联网面板正是 `TYPE_SYSTEM`。**不是设备不支持，是读取范围被自己关掉的**。v3.4 加 `roots(boolean)/all(boolean)` 按需并入，默认仍为 false |
| `GLOBAL_ACTION_BACK` 收不起快捷设置面板 | BACK 只能关面板里的详情页。改用反射 `StatusBarManager.collapsePanels()`（`EXPAND_STATUS_BAR`，normal 级权限），且是异步动画，要轮询等 ≤1.8s 再判，否则会把「正在收」误判成「收不起」 |
| 蓝牙页首屏没有「蓝牙」开关 | 这台 ROM 的「已连接的设备」页把整行删了，必须下钻：已连接的设备 → 连接偏好设置 → 蓝牙 → 「启用蓝牙」（`id=switch_widget`） |
| 反复跑飞行模式后 SIM 变 `POWER_OFF`，紧接着的搜网秒失败 | 直写 `Settings.Global.airplane_mode_on` 不一定能把 modem 重新拉起来；用界面上的飞行模式开关往返一次即恢复。出现时先查 `dumpsys telephony.registry` 的 `mVoiceRegState` |
| Android 17 上点「使用此 SIM 卡」开关没反应、确认弹窗不出现 | 文本先于转场稳定出现，`waitText` 一返回就点会被动画吞掉。已在 `openSimDetail()` 末尾静置 800ms，并在停用首击失败时重试一次；关掉系统动画验证过根因 |
| 跑完一轮后屏幕停在系统设置页，看着像卡死 | **v3.5 已解决**。`onFinished` 只更新界面和弹 toast，而那时前台是设置页、App 在后台，两件事用户都看不见 —— 「跑完了」和「卡死了」体感完全一样。新增 `comeBackToFront()`：`moveTaskToFront` 优先（`REORDER_TASKS`），400ms 后 `hasWindowFocus()` 仍 false 就退 `startActivity(REORDER_TO_FRONT)`。**v3.4 记的「挂在蓝牙项」就是它**，不是挂 |
| 蓝牙报「首屏找不到连接偏好设置」，但同一页明明有「启用蓝牙」 | **v3.5 已解决**。两处错：① `ACTION_BLUETOOTH_SETTINGS` 在这台 ROM 上直接落在「蓝牙」页，开关就在首屏，不需要下钻；② 「连接偏好设置」不是可点的行，它是那一页的**标题**（`content-desc` 挂在 `com.android.settings:id/collapsing_toolbar` 上），`clickRow` 点标题自然没反应。改成三级瀑布：开关在首屏 → 点「蓝牙」行 → 才下钻 |
| 上一轮跑完，下一轮蓝牙项就失败 | 同上。Settings 的返回栈会被原样恢复，上一轮把页面留在「蓝牙」或「连接偏好设置」，再发同一个 intent 只把旧页面顶上来。入口写成「首屏必须是已连接的设备」就必然断，v3.5 的瀑布式入口对落在哪一层都能收敛 |
| 系统 `bluetooth_on=0`，设置页「启用蓝牙」开关却显示为开 | 这个 ROM 的 Switch 渲染的是陈旧值/乐观值，点击仍按真实状态走（实测点一下 `bluetooth_on` 变 1）。引擎的 `toggleRadio()` 开头就 `if (radioOn(kind) == want) return true`，决策一律以系统状态为准，不受影响。**别为了这个去改点击逻辑** |
| `adb shell am force-stop` 之后无障碍全废 | 不只是重装才会掉：force-stop 会让 `dumpsys accessibility` 的 `Enabled services` 变空集。调试时用 `am start` 顶前台就够了，非要用 force-stop 就重跑一次 `settings put secure enabled_accessibility_services ...` |
| App 在前台时用 adb 补授权，药丸还显示「无障碍 未开」 | `refreshA11yChip()` 只在 `onResume` 跑。切一次后台再回来即刷新，不是 bug，但排查时会误导 |

### 换 ROM 时要改的常量

全部集中在 `NetTestEngine` 顶部，改这几处就够：

```java
T_HOME / T_NET / T_AIRPLANE / T_SIM / T_SIM_USE   // 页面与控件文案
T_AUTO_SELECT / T_CHOOSE_NET / T_PREF
T_WIFI_TILE / ID_WIFI_TOGGLE / T_CONN_PREFS / T_BT_ENTRY / T_BT_SWITCH   // v3.4 WLAN/蓝牙
SCAN_ERROR_WORDS    // 搜网失败提示词
CONFIRM_BUTTONS     // 停用确认弹窗按钮
ONBOARD_BUTTONS     // 启用 SIM 的引导按钮
isPrefOption()      // 制式文本白名单（现在收 LTE/5G/3G/2G 及「（推荐）」变体）
```

失败时日志会打印当时整屏文本（`页面：xxx | xxx`），照着补常量即可，不用猜。

---

## 6. 已知能力边界

- **制式**：按机型自动记（`SharedPreferences` 的 `caps_<MODEL>`）。CHAL1X 只有 LTE/3G/2G，
  界面会把 5G 置灰；换 5G 机器第一次跑到选项页就会自动记成含 5G，**不用改代码**。
- **飞行模式**：有 `WRITE_SECURE_SETTINGS` 时不需要无障碍；没权限才退回点界面。
- **WLAN / 蓝牙（v3.4 / v3.5）**：都要无障碍。WLAN 走「下拉快捷设置 → 点 WLAN 磁贴 →
  互联网面板里点 Switch」，需要 Android 12+ 的互联网面板（CHAL1X / Android 17 已跑通）；
  没有这个面板的 ROM 会明确报不可用，不会卡超时。蓝牙走三级瀑布入口
  （开关已在首屏 → 点「蓝牙」行 → 下钻「连接偏好设置」），对 Settings 返回栈恢复到
  哪一层都能收敛，见第 5 节。依赖 `WifiManager.setWifiEnabled` 那条路依然是死的，别再试。
- **每轮跑完会把 App 拉回前台**（v3.5）。中途手动按 HOME 离开也会被拉回来 ——
  测试本来就要反复抢前台，这是有意的。
- **不能自动切网络模式以外的系统项**：比如数据开关、VoLTE，没做。
- 测试期间会反复把系统设置推到前台，**别锁屏**。

---

## 7. 验收口径

一次完整跑（双卡、四项全开、制式 LTE+3G）预期 8~12 分钟，主要耗时在搜网（100~125s/卡）。

报告 JSON 在 `Android/data/com.example.modemtest/files/reports/`，
含每步耗时、结果、失败原因、运营商列表、参数快照。界面「打开报告目录」可直达。

---

_最后更新：2026-12-06，v3.5_
