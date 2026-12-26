@echo off
rem SPDX-License-Identifier: GPL-3.0-only
rem Builds the Android app of the Apitor remote (APK) on Windows 10/11, no admin rights.
rem
rem   build.cmd            check the tools (download what is missing) and build the APK
rem   build.cmd --flash    the same + install on the phone over USB (adb) and start it
rem   build.cmd --test     the same + core checks on this computer (JVM, vs apitor_remote.py)
rem   build.cmd --clean    delete android\build first
rem   build.cmd --serial ID  which phone to flash when several are connected
rem
rem Downloaded once into %LOCALAPPDATA%\apitor-wasd (or APITOR_CACHE):
rem JDK 21 (Eclipse Temurin) if there is no JDK 17+, and the Android SDK
rem (command-line tools, platforms;android-34, build-tools;34.0.0, platform-tools for --flash).
rem An installed SDK is used from ANDROID_HOME / ANDROID_SDK_ROOT, a JDK from JAVA_HOME.
rem Result: android\build\apitor-wasd.apk (signed with a debug key).
rem Needs curl.exe and tar.exe, both built into Windows 10 1803+ and Windows 11.
setlocal EnableExtensions EnableDelayedExpansion
chcp 65001 >nul

set "PLATFORM=android-34"
set "BUILD_TOOLS=34.0.0"
set "JDK_MAJOR=21"
set "CMDLINE_TOOLS_VERSION=11076708"
set "APP_ID=io.github.xelorr.apitorwasd"

set "ROOT=%~dp0"
if "%ROOT:~-1%"=="\" set "ROOT=%ROOT:~0,-1%"
set "APP=%ROOT%\android"
set "OUT=%APP%\build"

set "FLASH=0"
set "TEST=0"
set "CLEAN=0"
:args
if "%~1"=="" goto args_done
if /i "%~1"=="--flash" ( set "FLASH=1" & shift & goto args )
if /i "%~1"=="--test"  ( set "TEST=1" & shift & goto args )
if /i "%~1"=="--clean" ( set "CLEAN=1" & shift & goto args )
if /i "%~1"=="--serial" ( set "ANDROID_SERIAL=%~2" & shift & shift & goto args )
if /i "%~1"=="--help" goto help
if /i "%~1"=="-h" goto help
if /i "%~1"=="/?" goto help
echo [build] unknown flag: %~1 (see --help)
exit /b 2
:help
for /f "usebackq tokens=* delims=" %%L in (`findstr /b /c:"rem " "%~f0"`) do (
  set "LINE=%%L"
  set "LINE=!LINE:~4!"
  echo(!LINE!
  if "!LINE:~0,10!"=="Needs curl" exit /b 0
)
exit /b 0
:args_done

where curl.exe >nul 2>nul || ( echo [build] ERROR: curl.exe not found - Windows 10 1803+ is needed & exit /b 1 )
where tar.exe  >nul 2>nul || ( echo [build] ERROR: tar.exe not found - Windows 10 1803+ is needed & exit /b 1 )

rem --- cache: a path without non-ASCII letters (aapt2 and the SDK break on them) ---
if defined APITOR_CACHE (
  set "CACHE=%APITOR_CACHE%"
) else (
  set "CACHE=%LOCALAPPDATA%\apitor-wasd"
  powershell -NoProfile -Command "if ($env:LOCALAPPDATA -match '[^\x20-\x7E]') { exit 1 } else { exit 0 }" >nul 2>nul
  if errorlevel 1 set "CACHE=%SystemDrive%\apitor-wasd-cache"
)
if not exist "%CACHE%" mkdir "%CACHE%" || ( echo [build] ERROR: cannot create %CACHE% & exit /b 1 )
echo [build] cache: %CACHE%

set "JARCH=x64"
if /i "%PROCESSOR_ARCHITECTURE%"=="ARM64" set "JARCH=aarch64"
if /i "%PROCESSOR_ARCHITEW6432%"=="ARM64" set "JARCH=aarch64"

rem --- JDK 17+ ---
set "JAVA_BIN="
if defined JAVA_HOME call :try_jdk "%JAVA_HOME%\bin"
if not defined JAVA_BIN (
  for /f "delims=" %%J in ('where javac.exe 2^>nul') do if not defined JAVA_BIN call :try_jdk "%%~dpJ."
)
if not defined JAVA_BIN call :try_jdk "%CACHE%\jdk\bin"
if not defined JAVA_BIN (
  echo [build] JDK 17+ not found - downloading JDK %JDK_MAJOR% ^(Temurin^) to %CACHE%
  call :fetch "https://api.adoptium.net/v3/binary/latest/%JDK_MAJOR%/ga/windows/%JARCH%/jdk/hotspot/normal/eclipse" "%CACHE%\jdk.zip" || exit /b 1
  if exist "%CACHE%\jdk.tmp" rmdir /s /q "%CACHE%\jdk.tmp"
  if exist "%CACHE%\jdk" rmdir /s /q "%CACHE%\jdk"
  mkdir "%CACHE%\jdk.tmp"
  tar -xf "%CACHE%\jdk.zip" -C "%CACHE%\jdk.tmp" || ( echo [build] ERROR: cannot unpack the JDK & exit /b 1 )
  for /d %%D in ("%CACHE%\jdk.tmp\*") do move "%%D" "%CACHE%\jdk" >nul
  rmdir /s /q "%CACHE%\jdk.tmp"
  del /q "%CACHE%\jdk.zip"
  call :try_jdk "%CACHE%\jdk\bin"
)
if not defined JAVA_BIN ( echo [build] ERROR: no working JDK 17+ & exit /b 1 )
rem the real JDK folder (javac on PATH may be a javapath shortcut)
for /f "tokens=1,* delims==" %%A in ('call "%JAVA_BIN%\java.exe" -XshowSettings:properties -version 2^>^&1 ^| findstr /c:"java.home ="') do (
  for /f "tokens=*" %%X in ("%%B") do set "JAVA_HOME=%%X"
)
if exist "%JAVA_HOME%\bin\javac.exe" set "JAVA_BIN=%JAVA_HOME%\bin"
set "PATH=%JAVA_BIN%;%PATH%"
echo [build] JDK: %JAVA_HOME%

if "%CLEAN%"=="1" if exist "%OUT%" rmdir /s /q "%OUT%"
if not exist "%OUT%" mkdir "%OUT%"

rem relative paths inside the repository: spaces and non-ASCII in its path do not matter
pushd "%APP%"

if "%TEST%"=="1" (
  echo [build] core checks ^(JVM^)...
  if exist build\test-classes rmdir /s /q build\test-classes
  mkdir build\test-classes
  "%JAVA_BIN%\javac.exe" -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -d build\test-classes -sourcepath src src\io\github\xelorr\apitorwasd\core\Remote.java tests\CoreDiffTest.java tests\RemoteSmokeTest.java || goto fail
  call :find_python
  if defined PY (
    !PY! tests\gen_cases.py 400 > build\cases.txt || goto fail
    "%JAVA_BIN%\java.exe" -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp build\test-classes CoreDiffTest build\cases.txt || goto fail
  ) else (
    echo [build] no Python 3 - the comparison with apitor_remote.py is skipped
  )
  "%JAVA_BIN%\java.exe" -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp build\test-classes RemoteSmokeTest || goto fail
)

rem --- Android SDK ---
set "SDK="
if defined ANDROID_HOME call :try_sdk "%ANDROID_HOME%"
if not defined SDK if defined ANDROID_SDK_ROOT call :try_sdk "%ANDROID_SDK_ROOT%"
if not defined SDK call :try_sdk "%CACHE%\android-sdk"
if not defined SDK (
  set "SDK=%CACHE%\android-sdk"
  echo [build] Android SDK: components are missing - installing to !SDK!
  call :sdk_install "platforms;%PLATFORM%" "build-tools;%BUILD_TOOLS%" || goto fail
  set "SDK_OK="
  if exist "!SDK!\platforms\%PLATFORM%\android.jar" if exist "!SDK!\build-tools\%BUILD_TOOLS%\d8.bat" set "SDK_OK=1"
  if not defined SDK_OK ( echo [build] ERROR: the SDK is still incomplete after installing & goto fail )
)
set "ANDROID_HOME=%SDK%"
set "BT=%SDK%\build-tools\%BUILD_TOOLS%"
set "ANDROID_JAR=%SDK%\platforms\%PLATFORM%\android.jar"
if not defined AAPT2 set "AAPT2=%BT%\aapt2.exe"
if not defined ZIPALIGN set "ZIPALIGN=%BT%\zipalign.exe"
echo [build] Android SDK: %SDK%

rem --- the APK ---
echo [build] building the APK...
for %%D in (classes dex assets) do if exist build\%%D rmdir /s /q build\%%D
del /q build\*.apk build\res.zip build\classes.jar 2>nul
mkdir build\classes build\dex build\assets\programs
for %%F in ("%ROOT%\examples\*.txt" "%ROOT%\programs\*.txt") do (
  set "NAME=%%~nxF"
  if not "!NAME:~0,1!"=="_" copy /y "%%F" build\assets\programs\ >nul
)
"%AAPT2%" compile --dir res -o build\res.zip || goto fail
"%AAPT2%" link -o build\base.apk -I "%ANDROID_JAR%" --manifest AndroidManifest.xml --min-sdk-version 21 --target-sdk-version 34 -A build\assets build\res.zip || goto fail
"%JAVA_BIN%\javac.exe" -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "%ANDROID_JAR%" -d build\classes -sourcepath src src\io\github\xelorr\apitorwasd\app\MainActivity.java src\io\github\xelorr\apitorwasd\app\EditorActivity.java src\io\github\xelorr\apitorwasd\app\SettingsActivity.java || goto fail
"%JAVA_BIN%\jar.exe" cf build\classes.jar -C build\classes . || goto fail
call "%BT%\d8.bat" --release --min-api 21 --lib "%ANDROID_JAR%" --output build\dex build\classes.jar || goto fail
"%JAVA_BIN%\java.exe" tools\ApkTool.java add-dex build\base.apk build\dex\classes.dex build\unaligned.apk || goto fail
"%ZIPALIGN%" -p -f 4 build\unaligned.apk build\aligned.apk || goto fail

set "KEYSTORE=%CACHE%\debug.keystore"
if not exist "%KEYSTORE%" (
  if exist "%USERPROFILE%\.android\debug.keystore" (
    copy /y "%USERPROFILE%\.android\debug.keystore" "%KEYSTORE%" >nul
  ) else (
    "%JAVA_BIN%\keytool.exe" -genkeypair -keystore "%KEYSTORE%" -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >nul 2>nul || goto fail
  )
)
call "%BT%\apksigner.bat" sign --ks "%KEYSTORE%" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out build\apitor-wasd.apk build\aligned.apk || goto fail
call "%BT%\apksigner.bat" verify build\apitor-wasd.apk || goto fail
del /q build\base.apk build\unaligned.apk build\aligned.apk build\classes.jar build\apitor-wasd.apk.idsig 2>nul
echo [build] done: %OUT%\apitor-wasd.apk

if not "%FLASH%"=="1" ( popd & exit /b 0 )

rem --- --flash: install on the phone over USB ---
set "ADB=%SDK%\platform-tools\adb.exe"
if not exist "%ADB%" (
  set "ADB="
  for /f "delims=" %%A in ('where adb.exe 2^>nul') do if not defined ADB set "ADB=%%A"
)
if not defined ADB (
  call :sdk_install "platform-tools" || goto fail
  set "ADB=%SDK%\platform-tools\adb.exe"
)
"%ADB%" start-server >nul 2>nul
set "DEVICES=0"
set "UNAUTH=0"
for /f "skip=1 tokens=1,2" %%A in ('call "%ADB%" devices') do (
  if "%%B"=="device" set /a DEVICES+=1
  if "%%B"=="unauthorized" set /a UNAUTH+=1
)
if "%DEVICES%"=="0" (
  if not "%UNAUTH%"=="0" (
    echo [build] ERROR: accept "Allow USB debugging?" on the phone screen and run again
  ) else (
    echo [build] ERROR: no phone found - enable Developer options ^> USB debugging and connect the cable
  )
  goto fail
)
if not defined ANDROID_SERIAL if %DEVICES% GTR 1 (
  echo [build] ERROR: several devices are connected - pick one: --serial ID ^(see: adb devices^)
  goto fail
)
echo [build] installing on the phone...
"%ADB%" install -r build\apitor-wasd.apk > build\adb-install.log 2>&1
if errorlevel 1 (
  type build\adb-install.log
  findstr /c:"INSTALL_FAILED_UPDATE_INCOMPATIBLE" build\adb-install.log >nul && echo [build] a build with another signature is installed - remove it: adb uninstall %APP_ID%
  goto fail
)
"%ADB%" shell am start -n %APP_ID%/.app.MainActivity >nul
echo [build] installed and started
popd
exit /b 0

:fail
popd
echo [build] FAILED
exit /b 1

rem ===================================================================== helpers
:try_jdk
rem %1 - a bin folder; accepted when it has javac 17+
if not exist "%~1\javac.exe" exit /b 1
if not exist "%~1\java.exe" exit /b 1
set "VER="
for /f "tokens=2" %%V in ('call "%~1\javac.exe" -version 2^>^&1') do if not defined VER set "VER=%%V"
if not defined VER exit /b 1
set "MAJ=0"
for /f "tokens=1,2 delims=.-+" %%A in ("%VER%") do (
  set "MAJ=%%A"
  if "%%A"=="1" set "MAJ=%%B"
)
if !MAJ! GEQ 17 for %%P in ("%~1") do set "JAVA_BIN=%%~fP"
exit /b 0

:try_sdk
if exist "%~1\platforms\%PLATFORM%\android.jar" if exist "%~1\build-tools\%BUILD_TOOLS%\d8.bat" if exist "%~1\build-tools\%BUILD_TOOLS%\apksigner.bat" set "SDK=%~1"
exit /b 0

:find_python
set "PY="
py -3 -c "import sys" >nul 2>nul && set "PY=py -3"
if not defined PY python -c "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)" >nul 2>nul && set "PY=python"
exit /b 0

:fetch
echo [build] downloading %~1
curl.exe -fL --retry 3 --connect-timeout 30 -o "%~2.part" "%~1" || ( echo [build] ERROR: download failed ^(no internet or a proxy?^) & exit /b 1 )
move /y "%~2.part" "%~2" >nul
exit /b 0

:sdk_install
rem sdkmanager packages are the arguments
set "SM=%SDK%\cmdline-tools\latest\bin\sdkmanager.bat"
if not exist "%SM%" (
  call :fetch "https://dl.google.com/android/repository/commandlinetools-win-%CMDLINE_TOOLS_VERSION%_latest.zip" "%CACHE%\cmdline-tools.zip" || exit /b 1
  if exist "%SDK%\cmdline-tools.tmp" rmdir /s /q "%SDK%\cmdline-tools.tmp"
  mkdir "%SDK%\cmdline-tools.tmp"
  tar -xf "%CACHE%\cmdline-tools.zip" -C "%SDK%\cmdline-tools.tmp" || exit /b 1
  if not exist "%SDK%\cmdline-tools" mkdir "%SDK%\cmdline-tools"
  if exist "%SDK%\cmdline-tools\latest" rmdir /s /q "%SDK%\cmdline-tools\latest"
  move "%SDK%\cmdline-tools.tmp\cmdline-tools" "%SDK%\cmdline-tools\latest" >nul
  rmdir /s /q "%SDK%\cmdline-tools.tmp"
  del /q "%CACHE%\cmdline-tools.zip"
)
echo [build] accepting the Android SDK licenses ^(Google's terms, sdkmanager --licenses^)
(for /l %%i in (1,1,30) do @echo y) | "%SM%" --sdk_root="%SDK%" --licenses >nul 2>nul
echo [build] installing %* ^(a few minutes, once^)
call "%SM%" --sdk_root="%SDK%" %* || exit /b 1
exit /b 0
