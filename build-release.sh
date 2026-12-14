#!/bin/sh
# 本地生产包。仅生成 APK，不安装、不上传。
set -eu

die() {
    printf '错误：%s\n' "$*" >&2
    exit 1
}

root=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
app="$root/android/app"
signing="$root/../retroapp/android/key.properties"
work="$HOME/peanuts-build"
rebuild=false
case "${1:-}" in
    -h|--help)
        echo "用法：$0 [--rebuild-stage] [版本号]"
        echo "版本默认读取 peanuts/VERSION。首次构建使用 ~/peanuts-build，或设置 NX_PACK_STAGE 复用已有引擎。"
        echo "构建工具使用 Python 3.12 或更高版本，首次运行会在独立环境中安装 fonttools。"
        echo "--rebuild-stage 会重新生成 ~/peanuts-build 下的原生引擎。"
        exit 0 ;;
    --rebuild-stage) rebuild=true; shift ;;
esac
[ "$#" -le 1 ] || die "用法：$0 [--rebuild-stage] [版本号]"
version=${1:-$(cat "$root/peanuts/VERSION")}
printf '%s\n' "$version" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(\.[0-9]+)?$' || die "版本号格式应为 X.Y.Z 或 X.Y.Z.W"

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export PATH="$PATH:$ANDROID_HOME/cmake/3.22.1/bin:$HOME/.dotnet:/usr/local/share/dotnet"
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    JAVA_HOME=$(/usr/libexec/java_home -v 17 2>/dev/null || true)
    export JAVA_HOME
fi
[ -x "${JAVA_HOME:-}/bin/java" ] || command -v java >/dev/null || die "请设置 JDK 17 的 JAVA_HOME"
[ -f "$ANDROID_HOME/platforms/android-36/android.jar" ] || die "缺少 Android SDK Platform 36"
[ -d "$ANDROID_NDK_HOME/toolchains/llvm" ] || die "缺少 Android NDK 28.2.13676358"
[ -r "$signing" ] || die "无法读取 RetroApp 的 android/key.properties"
for name in prod.keys title.keys; do
    asset="$app/src/peanuts/assets/keys/$name"
    [ -f "$asset" ] && [ -r "$asset" ] && [ -s "$asset" ] || die "本地资源 $name 缺失或链接已失效"
done
echo "此 APK 包含可提取的私密资源，请勿公开分发。"

# game.py 使用了 Python 3.12 的 f-string 语法。CMake 还可能缓存旧的 Conda 解释器。
unset PYTHONHOME PYTHONPATH
venv="$work/build-python"
python="$venv/bin/python3"
modern_python() {
    "$1" -c 'import sys; sys.exit(sys.version_info < (3, 12))' 2>/dev/null
}
if ! modern_python "$python"; then
    for candidate in python3.14 python3.13 python3.12 python3 /opt/homebrew/bin/python3; do
        if modern_python "$candidate"; then
            "$candidate" -m venv "$venv"
            break
        fi
    done
    modern_python "$python" || die "缺少 Python 3.12 或更高版本，请安装 Python 3.14"
fi
export VIRTUAL_ENV="$venv"
export PATH="$venv/bin:$PATH"
if ! "$python" -c 'import fontTools.ttLib' 2>/dev/null; then
    "$python" -m pip install --disable-pip-version-check --only-binary=:all: fonttools
fi
printf '构建解释器 %s\n' "$python"
"$python" --version

stage_ready() {
    for lib in python3.14 nxpack zbicdec cra dmsh_xlate SPIRV-Tools-shared dmsh_spvn dmsh_rwspin unoodle; do
        [ -s "$1/lib/lib$lib.so" ] || return 1
    done
    py="$1/python/lib/python3.14"
    [ -s "$1/python/bin/nxpack_worker" ] && [ -s "$py/os.py" ] &&
        [ -s "$py/site-packages/lz4/frame/_frame.cpython-314-aarch64-linux-android.so" ] &&
        [ -s "$py/lib-dynload/_nxyaz0.cpython-314-aarch64-linux-android.so" ]
}

stage=${NX_PACK_STAGE:-$work/stage}
if [ -n "${NX_PACK_STAGE:-}" ]; then
    [ "$rebuild" = false ] || die "重建默认引擎前请取消 NX_PACK_STAGE，避免覆盖外部目录"
elif [ "$rebuild" = true ] || ! stage_ready "$stage"; then
    for tool in zsh cmake ninja curl git patch; do
        command -v "$tool" >/dev/null || die "准备原生引擎需要 $tool"
    done
    command -v dotnet >/dev/null && dotnet --list-sdks | grep -q '^10\.' ||
        die "准备原生引擎需要 .NET 10 SDK，请安装后重试"
    echo "正在准备原生引擎，首次运行需要联网下载依赖。"
    zsh "$root/peanuts/scripts/ondevice-stage.sh" "$work" all
fi
stage_ready "$stage" || die "原生引擎目录不完整：$stage"
stage=$(CDPATH= cd -P "$stage" && pwd)

# 通用引擎的正式版需要完整的私有预热文件。没有配置时使用项目支持的逐游戏编译。
generic=false
if [ -n "${PN_PREWARM_SEEDS:-}" ]; then
    PN_PREWARM_SEEDS=$(CDPATH= cd -P "$PN_PREWARM_SEEDS" && pwd) || die "预热文件目录不可用"
    export PN_PREWARM_SEEDS
    generic=true
fi

cd "$app"
printf '正在构建 Peanuts Native %s，通用引擎 %s\n' "$version" "$generic"
./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx4g apk \
    -PnxApp=peanuts -PnxAppId=peanuts -PnxRelease=true \
    "-PnxVersion=$version" "-PnxSigningProperties=$signing" "-PnxPython=$python" \
    -PnxPackEngine=native "-PnxPackStage=$stage" \
    "-PnxGenericHost=$generic" -PnxKits=bundled

apk="$app/out/peanuts-native-$version.apk"
[ -s "$apk" ] || die "未找到生成的 APK：$apk"
printf '生产包已生成：%s\n' "$apk"
