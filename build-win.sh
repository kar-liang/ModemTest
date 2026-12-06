#!/bin/sh
# ============================================================================
# build-win.sh —— 在 Windows 本机（Git Bash）构建 ModemTest，不依赖 Docker
#
# 与 build.sh 的区别：build.sh 跑在 NAS 的容器里（/sdk、/x 那些路径）；
# 这个脚本走本机 SDK，用于改完代码立刻验证能不能编过、能不能出可安装的 APK。
#
# 前置：JDK 17+，Android SDK 里有 platforms/android-35 + build-tools/34.0.0
# 用法：./build-win.sh [platform版本]     例：./build-win.sh android-35
# ============================================================================
set -e

SDK="${SDK:-C:/Users/YuanL/AppData/Local/Android/Sdk}"
# 必须 35+：build-tools/34.0.0 里的 R8 8.2.2 解析不了 JDK 21 编译出的 class，
# 会在某个匿名类上抛 "NullPointerException: String.length() ... parameter1 is null"（实测 MainActivity$10）。
BT="$SDK/build-tools/35.0.0"
PLATFORM_VER="${1:-android-35}"
PLAT="$SDK/platforms/$PLATFORM_VER/android.jar"

HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$HERE/out"
GEN="$HERE/gen"
CLS="$HERE/classes"

# javac / d8 是原生 Windows 程序，读不到 MSYS 的 /c/... 路径。
# cygpath -m 给出 C:/Users/... 这种混式路径，两边都认。
if command -v cygpath >/dev/null 2>&1; then
  OUT_W="$(cygpath -m "$OUT")"
  GEN_W="$(cygpath -m "$GEN")"
  CLS_W="$(cygpath -m "$CLS")"
  SRCS_W="$(cygpath -m "$HERE/sources.txt")"
else
  OUT_W="$OUT"; GEN_W="$GEN"; CLS_W="$CLS"; SRCS_W="$HERE/sources.txt"
fi

echo "=== 0) 环境检查 ==="
[ -f "$PLAT" ] || { echo "X 找不到 $PLAT"; exit 1; }
[ -x "$BT/aapt.exe" ] || { echo "X 找不到 $BT/aapt.exe"; exit 1; }
java -version 2>&1 | head -1
echo "   platform: $PLATFORM_VER"
echo "   输出目录: $OUT"

rm -rf "$OUT" "$GEN" "$CLS"
mkdir -p "$OUT" "$GEN" "$CLS"

echo "=== 1) aapt：打包资源 + 生成 R.java ==="
"$BT/aapt.exe" package -f -m -J "$GEN" -M "$HERE/AndroidManifest.xml" -S "$HERE/res" -I "$PLAT"
echo "   R.java: $(find "$GEN" -name 'R.java' | head -1)"

echo "=== 2) javac 编译 ==="
( cd "$HERE" && find gen src -name '*.java' > sources.txt )
echo "   源文件 $(wc -l < "$HERE/sources.txt") 个"
# -source 8：d8 侧只看字节码版本，8 足够；JDK 21 对 8 会警告 version obsolete，用 -Xlint:-options 压掉
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$PLAT" -classpath "$PLAT" -d "$CLS_W" @"$SRCS_W"
echo "   class $(find "$CLS" -name '*.class' | wc -l) 个"

echo "=== 3) d8 dex ==="
( cd "$HERE" && "$BT/d8.bat" --min-api 26 --release --lib "$PLAT" --output "$OUT_W" \
  $(find classes -name '*.class') )
echo "   dex: $(ls "$OUT"/*.dex 2>/dev/null | tr '\n' ' ')"

echo "=== 4) 打包 + 对齐 + 签名 ==="
"$BT/aapt.exe" package -f -M "$HERE/AndroidManifest.xml" -S "$HERE/res" -I "$PLAT" -F "$OUT/unsigned.apk"
# 用 aapt add 加 dex：jar uf 会重写 zip 头，破坏 resources.arsc 的 4 字节对齐
(cd "$OUT" && "$BT/aapt.exe" add -f unsigned.apk classes.dex)

KS="$HERE/debug.keystore"
# 兼容旧布局：证书原来放在仓库上一级（$HERE/../debug.keystore）。
# 换机器/换目录时找不到就退回那个位置，都没有才重新生成。
if [ ! -f "$KS" ] && [ -f "$HERE/../debug.keystore" ]; then
  KS="$HERE/../debug.keystore"
fi
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
  echo "   已生成 debug.keystore"
fi
"$BT/zipalign.exe" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/ModemTest.apk" "$OUT/aligned.apk"
rm -f "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "=== 5) 自校验 ==="
"$BT/zipalign.exe" -c -p 4 "$OUT/ModemTest.apk" && echo "   zipalign 4-byte OK"
"$BT/apksigner.bat" verify --print-certs "$OUT/ModemTest.apk" | head -3
"$BT/aapt.exe" dump badging "$OUT/ModemTest.apk" 2>/dev/null \
  | grep -E "^package|launchable-activity|uses-permission" | head -10
echo "---"
echo "产物: $OUT/ModemTest.apk  ($(stat -c %s "$OUT/ModemTest.apk") 字节)"
echo "BUILD_OK"
