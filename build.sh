#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Сборка Android-приложения пульта (APK) — Linux и macOS, без прав администратора.
#
#   ./build.sh            проверить инструменты (нет — скачать) и собрать APK
#   ./build.sh --flash    то же + поставить на телефон по USB (adb) и запустить
#   ./build.sh --test     то же + проверки ядра на компьютере (JVM, сверка с Python)
#   ./build.sh --clean    удалить android/build перед сборкой
#
# Что скачивается (один раз, в ~/.cache/apitor-wasd или ~/Library/Caches/apitor-wasd;
# своё место — переменная APITOR_CACHE):
#   * JDK 21 (Eclipse Temurin), если в системе нет JDK 17+;
#   * Android SDK: command-line tools, platforms;android-34, build-tools;34.0.0
#     (+ platform-tools для --flash, если adb нет в системе).
# Уже установленный SDK подхватывается из ANDROID_HOME / ANDROID_SDK_ROOT.
#
# Готовый файл: android/build/apitor-wasd.apk (подписан отладочным ключом).
#
# Переменные окружения:
#   APITOR_CACHE=…       куда качать JDK и SDK
#   JAVA_HOME=…          свой JDK 17+
#   ANDROID_HOME=…       свой Android SDK
#   ANDROID_SERIAL=…     какой телефон прошивать, если подключено несколько
#   AAPT2=… ZIPALIGN=…   свои aapt2/zipalign (например, для Linux ARM64)
set -euo pipefail

PLATFORM=android-34
BUILD_TOOLS=34.0.0
JDK_MAJOR=21
CMDLINE_TOOLS_VERSION=11076708
APP_ID=io.github.xelorr.apitorwasd

case "$0" in
  */*) ROOT="${0%/*}" ;;
  *)   ROOT="." ;;
esac
ROOT="$(cd "$ROOT" && pwd)"
APP="$ROOT/android"
OUT="$APP/build"

RU_MSG=0
case "${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}" in
  ru*|*_RU*|*RU*) RU_MSG=1 ;;
esac
msg()  { if [ "$RU_MSG" = 1 ]; then printf '[build] %s\n' "$1"; else printf '[build] %s\n' "$2"; fi; }
die()  { if [ "$RU_MSG" = 1 ]; then printf '[build] ОШИБКА: %s\n' "$1" >&2; else printf '[build] ERROR: %s\n' "$2" >&2; fi; exit 1; }

FLASH=0; TEST=0; CLEAN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --flash) FLASH=1 ;;
    --test)  TEST=1 ;;
    --clean) CLEAN=1 ;;
    --serial) shift; export ANDROID_SERIAL="${1:-}" ;;
    -h|--help)
      sed -n '3,24p' "$0" | sed 's/^# \{0,1\}//'
      exit 0 ;;
    *) die "неизвестный флаг: $1 (см. --help)" "unknown flag: $1 (see --help)" ;;
  esac
  shift
done

# ---------------------------------------------------------------------------
# Система
# ---------------------------------------------------------------------------
OS="$(uname -s)"
ARCH="$(uname -m)"
case "$OS" in
  Linux)  HOST=linux ;;
  Darwin) HOST=mac ;;
  *) die "эта ОС не поддерживается скриптом ($OS) — на Windows запустите build.cmd" \
         "this OS is not supported ($OS) — on Windows run build.cmd" ;;
esac
case "$ARCH" in
  x86_64|amd64) JARCH=x64 ;;
  aarch64|arm64) JARCH=aarch64 ;;
  *) die "архитектура $ARCH не поддерживается (нужен x86_64 или arm64)" \
         "architecture $ARCH is not supported (x86_64 or arm64 needed)" ;;
esac
MUSL=0
if [ "$HOST" = linux ] && { [ -e /etc/alpine-release ] || ldd --version 2>&1 | grep -qi musl; }; then
  MUSL=1
fi

if [ -n "${APITOR_CACHE:-}" ]; then
  CACHE="$APITOR_CACHE"
elif [ "$HOST" = mac ]; then
  CACHE="$HOME/Library/Caches/apitor-wasd"
else
  CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/apitor-wasd"
fi
mkdir -p "$CACHE"

# ---------------------------------------------------------------------------
# Скачивание и распаковка (curl, wget или python3 — что найдётся)
# ---------------------------------------------------------------------------
fetch() {  # fetch URL FILE
  local url="$1" dest="$2"
  msg "скачиваю $url" "downloading $url"
  rm -f "$dest.part"
  if command -v curl >/dev/null 2>&1; then
    curl -fL --retry 3 --connect-timeout 30 -o "$dest.part" "$url"
  elif command -v wget >/dev/null 2>&1; then
    wget -q --show-progress -O "$dest.part" "$url" || wget -q -O "$dest.part" "$url"
  elif command -v python3 >/dev/null 2>&1; then
    python3 - "$url" "$dest.part" <<'PY'
import sys, urllib.request
urllib.request.urlretrieve(sys.argv[1], sys.argv[2])
PY
  else
    die "нечем скачивать: нужен curl, wget или python3" "nothing to download with: curl, wget or python3 is needed"
  fi || die "не удалось скачать $url (нет интернета или прокси?)" "could not download $url (no internet or a proxy?)"
  mv "$dest.part" "$dest"
}

unzip_to() {  # unzip_to ZIP DIR
  local zip="$1" dir="$2"
  mkdir -p "$dir"
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$zip" -d "$dir"
  elif command -v bsdtar >/dev/null 2>&1; then
    bsdtar -xf "$zip" -C "$dir"
  elif command -v python3 >/dev/null 2>&1; then
    python3 - "$zip" "$dir" <<'PY'
import os, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    for info in z.infolist():
        path = z.extract(info, sys.argv[2])
        mode = (info.external_attr >> 16) & 0o777
        if mode:
            os.chmod(path, mode)
PY
  elif [ -n "${JAVA_BIN:-}" ]; then
    (cd "$dir" && "$JAVA_BIN/jar" xf "$zip")
    find "$dir" -type f \( -path '*/bin/*' -o -name 'aapt*' -o -name 'zipalign' -o -name 'adb' \) -exec chmod +x {} +
  else
    die "нечем распаковать zip: нужен unzip, bsdtar или python3" "nothing to unzip with: unzip, bsdtar or python3 is needed"
  fi
}

# ---------------------------------------------------------------------------
# JDK 17+
# ---------------------------------------------------------------------------
java_major() {  # java_major /path/to/bin -> 21
  local v
  v="$("$1/javac" -version 2>&1 | head -n1 | sed -E 's/^javac ([0-9]+)(\.([0-9]+))?.*/\1 \3/')" || return 1
  set -- $v
  if [ "${1:-0}" = 1 ]; then echo "${2:-0}"; else echo "${1:-0}"; fi
}

real_dir() {  # каталог настоящего файла (через симлинки /usr/bin/javac -> …/jdk/bin/javac)
  local f="$1"
  if readlink -f "$f" >/dev/null 2>&1; then f="$(readlink -f "$f")"
  elif command -v python3 >/dev/null 2>&1; then f="$(python3 -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' "$f")"
  fi
  dirname "$f"
}

find_jdk() {
  local cand path_javac=/nonexistent
  command -v javac >/dev/null 2>&1 && path_javac="$(real_dir "$(command -v javac)")"
  for cand in "${JAVA_HOME:-/nonexistent}/bin" "$path_javac" \
              "$CACHE"/jdk/bin "$CACHE"/jdk/Contents/Home/bin; do
    [ -n "$cand" ] && [ -x "$cand/javac" ] && [ -x "$cand/java" ] || continue
    if [ "$(java_major "$cand" 2>/dev/null || echo 0)" -ge 17 ]; then
      JAVA_BIN="$(cd "$cand" && pwd -P)"
      return 0
    fi
  done
  return 1
}

install_jdk() {
  local os="$HOST"
  [ "$MUSL" = 1 ] && os=alpine-linux
  local url="https://api.adoptium.net/v3/binary/latest/$JDK_MAJOR/ga/$os/$JARCH/jdk/hotspot/normal/eclipse"
  local tgz="$CACHE/jdk-$JDK_MAJOR.tar.gz"
  fetch "$url" "$tgz"
  rm -rf "$CACHE/jdk.tmp" "$CACHE/jdk"
  mkdir -p "$CACHE/jdk.tmp"
  tar -xzf "$tgz" -C "$CACHE/jdk.tmp"
  mv "$CACHE/jdk.tmp"/*/ "$CACHE/jdk"
  rm -rf "$CACHE/jdk.tmp" "$tgz"
}

if ! find_jdk; then
  msg "JDK 17+ не найден — скачиваю JDK $JDK_MAJOR (Temurin) в $CACHE" \
      "JDK 17+ not found — downloading JDK $JDK_MAJOR (Temurin) to $CACHE"
  install_jdk
  find_jdk || die "скачанный JDK не запускается (NixOS? используйте JAVA_HOME со своим JDK)" \
                  "the downloaded JDK does not run (NixOS? set JAVA_HOME to your own JDK)"
fi
if [ -d "$JAVA_BIN/../Contents/Home" ]; then
  export JAVA_HOME="$(cd "$JAVA_BIN/../Contents/Home" && pwd)"
else
  export JAVA_HOME="$(cd "$JAVA_BIN/.." && pwd)"
fi
export PATH="$JAVA_BIN:$PATH"
msg "JDK: $JAVA_HOME (javac $(java_major "$JAVA_BIN"))" "JDK: $JAVA_HOME (javac $(java_major "$JAVA_BIN"))"

# ---------------------------------------------------------------------------
# Проверки ядра на компьютере (--test): до сборки, чтобы падать быстро
# ---------------------------------------------------------------------------
run_tests() {
  local tc="$OUT/test-classes"
  rm -rf "$tc"; mkdir -p "$tc"
  msg "проверки ядра (JVM)…" "core checks (JVM)…"
  (cd "$APP" && "$JAVA_BIN/javac" -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -d "$tc" \
      -sourcepath src src/io/github/xelorr/apitorwasd/core/Remote.java tests/CoreDiffTest.java tests/RemoteSmokeTest.java)
  if command -v python3 >/dev/null 2>&1; then
    python3 "$APP/tests/gen_cases.py" 400 > "$OUT/cases.txt"
    "$JAVA_BIN/java" -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp "$tc" CoreDiffTest "$OUT/cases.txt"
  else
    msg "python3 нет — сверка с apitor_remote.py пропущена" "no python3 — comparison with apitor_remote.py skipped"
  fi
  LANG=C.UTF-8 "$JAVA_BIN/java" -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp "$tc" RemoteSmokeTest
}
[ "$CLEAN" = 1 ] && rm -rf "$OUT"
mkdir -p "$OUT"
[ "$TEST" = 1 ] && run_tests

# ---------------------------------------------------------------------------
# Android SDK
# ---------------------------------------------------------------------------
sdk_ok() {  # sdk_ok DIR
  [ -f "$1/platforms/$PLATFORM/android.jar" ] && [ -d "$1/build-tools/$BUILD_TOOLS" ] \
    && [ -e "$1/build-tools/$BUILD_TOOLS/d8" ] && [ -e "$1/build-tools/$BUILD_TOOLS/apksigner" ]
}

SDK=""
for cand in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$CACHE/android-sdk"; do
  [ -n "$cand" ] || continue
  if sdk_ok "$cand"; then SDK="$cand"; break; fi
done

sdkmanager_in() {  # sdkmanager_in SDK -> путь к sdkmanager
  local s
  for s in "$1/cmdline-tools/latest/bin/sdkmanager" "$1"/cmdline-tools/*/bin/sdkmanager "$1/tools/bin/sdkmanager"; do
    [ -x "$s" ] && { echo "$s"; return 0; }
  done
  return 1
}

install_sdk_packages() {  # install_sdk_packages SDK пакеты…
  local sdk="$1"; shift
  local sm
  if ! sm="$(sdkmanager_in "$sdk")"; then
    local zip="$CACHE/cmdline-tools.zip"
    fetch "https://dl.google.com/android/repository/commandlinetools-$HOST-${CMDLINE_TOOLS_VERSION}_latest.zip" "$zip"
    rm -rf "$sdk/cmdline-tools.tmp"
    unzip_to "$zip" "$sdk/cmdline-tools.tmp"
    mkdir -p "$sdk/cmdline-tools"
    rm -rf "$sdk/cmdline-tools/latest"
    mv "$sdk/cmdline-tools.tmp/cmdline-tools" "$sdk/cmdline-tools/latest"
    rm -rf "$sdk/cmdline-tools.tmp" "$zip"
    sm="$sdk/cmdline-tools/latest/bin/sdkmanager"
  fi
  msg "принимаю лицензии Android SDK (это условия Google — sdkmanager --licenses)" \
      "accepting the Android SDK licenses (Google's terms — sdkmanager --licenses)"
  yes 2>/dev/null | "$sm" --sdk_root="$sdk" --licenses >/dev/null 2>&1 || true
  msg "ставлю $* (несколько минут, один раз)" "installing $* (a few minutes, once)"
  "$sm" --sdk_root="$sdk" "$@" || die "sdkmanager не справился" "sdkmanager failed"
}

if [ -z "$SDK" ]; then
  SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$CACHE/android-sdk}}"
  if ! mkdir -p "$SDK" 2>/dev/null || [ ! -w "$SDK" ]; then SDK="$CACHE/android-sdk"; mkdir -p "$SDK"; fi
  msg "Android SDK: не хватает компонентов — ставлю в $SDK" "Android SDK: components missing — installing to $SDK"
  install_sdk_packages "$SDK" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS"
  sdk_ok "$SDK" || die "после установки SDK всё ещё неполный ($SDK)" "the SDK is still incomplete after installing ($SDK)"
fi
export ANDROID_HOME="$SDK"
BT="$SDK/build-tools/$BUILD_TOOLS"
ANDROID_JAR="$SDK/platforms/$PLATFORM/android.jar"
AAPT2="${AAPT2:-$BT/aapt2}"
ZIPALIGN="${ZIPALIGN:-$BT/zipalign}"
msg "Android SDK: $SDK" "Android SDK: $SDK"

if ! "$AAPT2" version >/dev/null 2>&1; then
  if [ "$HOST" = linux ] && [ "$JARCH" = aarch64 ]; then
    die "aapt2 из Google build-tools собран только для x86_64. На Linux ARM64: поставьте box64 или qemu-user (binfmt) — aapt2 запустится через них, либо укажите AAPT2=… и ZIPALIGN=… на arm64-сборки, либо соберите на x86_64/macOS/Windows" \
        "Google's aapt2 is built for x86_64 only. On Linux ARM64: install box64 or qemu-user (binfmt) so aapt2 runs through it, or point AAPT2=… and ZIPALIGN=… to arm64 builds, or build on x86_64/macOS/Windows"
  elif [ "$MUSL" = 1 ]; then
    die "aapt2 собран под glibc, а здесь musl (Alpine): нужен пакет gcompat, либо AAPT2=… и ZIPALIGN=… на свои сборки" \
        "aapt2 is built for glibc but this is musl (Alpine): the gcompat package is needed, or AAPT2=… and ZIPALIGN=… pointing to your own builds"
  elif [ -e /etc/NIXOS ]; then
    die "NixOS не запускает чужие бинарники: включите programs.nix-ld или задайте AAPT2/ZIPALIGN из nixpkgs (androidenv)" \
        "NixOS does not run foreign binaries: enable programs.nix-ld or set AAPT2/ZIPALIGN from nixpkgs (androidenv)"
  elif [ "$HOST" = mac ]; then
    die "aapt2 не запускается: на Mac с Apple Silicon нужна Rosetta 2 (softwareupdate --install-rosetta)" \
        "aapt2 does not run: on Apple Silicon Macs Rosetta 2 is needed (softwareupdate --install-rosetta)"
  else
    die "aapt2 не запускается ($AAPT2)" "aapt2 does not run ($AAPT2)"
  fi
fi

# ---------------------------------------------------------------------------
# Сборка APK
# ---------------------------------------------------------------------------
msg "собираю APK…" "building the APK…"
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/assets" "$OUT"/*.apk "$OUT/res.zip"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/assets/programs"

# примеры программ из репозитория — в assets (ставятся при первом запуске)
for f in "$ROOT"/examples/*.txt "$ROOT"/programs/*.txt; do
  [ -f "$f" ] || continue
  case "${f##*/}" in _*) continue ;; esac
  cp "$f" "$OUT/assets/programs/"
done

"$AAPT2" compile --dir "$APP/res" -o "$OUT/res.zip"
"$AAPT2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" --manifest "$APP/AndroidManifest.xml" \
  --min-sdk-version 21 --target-sdk-version 34 -A "$OUT/assets" "$OUT/res.zip"

(cd "$APP" && "$JAVA_BIN/javac" -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 \
    -bootclasspath "$ANDROID_JAR" -d "$OUT/classes" -sourcepath src \
    src/io/github/xelorr/apitorwasd/app/MainActivity.java \
    src/io/github/xelorr/apitorwasd/app/EditorActivity.java \
    src/io/github/xelorr/apitorwasd/app/SettingsActivity.java)
"$JAVA_BIN/jar" cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --release --min-api 21 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/classes.jar"
"$JAVA_BIN/java" "$APP/tools/ApkTool.java" add-dex "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unaligned.apk"
"$ZIPALIGN" -p -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

KEYSTORE="$CACHE/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  if [ -f "$HOME/.android/debug.keystore" ]; then
    cp "$HOME/.android/debug.keystore" "$KEYSTORE"
  else
    "$JAVA_BIN/keytool" -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
      -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
  fi
fi
APK="$OUT/apitor-wasd.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify "$APK"
rm -f "$OUT/base.apk" "$OUT/unaligned.apk" "$OUT/aligned.apk" "$OUT/classes.jar" "$APK.idsig"
msg "готово: $APK" "done: $APK"

# ---------------------------------------------------------------------------
# --flash: поставить на телефон по USB
# ---------------------------------------------------------------------------
[ "$FLASH" = 1 ] || exit 0
ADB=""
if [ -x "$SDK/platform-tools/adb" ]; then
  ADB="$SDK/platform-tools/adb"
elif command -v adb >/dev/null 2>&1; then
  ADB="$(command -v adb)"
else
  install_sdk_packages "$SDK" "platform-tools"
  ADB="$SDK/platform-tools/adb"
fi
"$ADB" start-server >/dev/null 2>&1 || true
DEVICES="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}')"
UNAUTH="$("$ADB" devices | awk 'NR>1 && $2=="unauthorized" {print $1}')"
if [ -z "$DEVICES" ]; then
  [ -n "$UNAUTH" ] && die "телефон не разрешил отладку — подтвердите запрос «Разрешить отладку по USB?» на экране и повторите" \
                         "the phone has not authorized debugging — accept «Allow USB debugging?» on its screen and retry"
  die "телефон не найден: включите «Для разработчиков → Отладка по USB» и подключите кабель (на Linux может понадобиться правило udev)" \
      "no phone found: enable «Developer options → USB debugging» and connect the cable (Linux may need a udev rule)"
fi
if [ -z "${ANDROID_SERIAL:-}" ] && [ "$(printf '%s\n' "$DEVICES" | wc -l)" -gt 1 ]; then
  die "подключено несколько устройств — выберите одно: --serial ID (список: adb devices)" \
      "several devices are connected — pick one: --serial ID (list: adb devices)"
fi
msg "ставлю на телефон…" "installing on the phone…"
if ! OUTPUT="$("$ADB" install -r "$APK" 2>&1)"; then
  printf '%s\n' "$OUTPUT" >&2
  case "$OUTPUT" in
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*|*signatures\ do\ not\ match*)
      die "на телефоне стоит версия с другой подписью — удалите её: adb uninstall $APP_ID" \
          "the phone has a build with a different signature — remove it: adb uninstall $APP_ID" ;;
  esac
  die "adb install не удался" "adb install failed"
fi
"$ADB" shell am start -n "$APP_ID/.app.MainActivity" >/dev/null
msg "установлено и запущено" "installed and started"
