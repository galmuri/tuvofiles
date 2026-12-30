@echo off
chcp 65001 >nul
setlocal EnableExtensions
cd /d "%~dp0"
rem 콘솔을 클릭해도 빌드가 멈추지 않게 "빠른 편집 모드"를 끈다 (실패해도 무시)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0noquickedit.ps1" >nul 2>nul

rem ===== materialfiles (My Files, 개인용) =====
rem 사용법: 2_build.bat [all | apk | aab | debug | clean | rebuild]
rem   (인자 없음 = all: release APK 와 AAB 를 둘 다 만들어 out 에 복사, clean = gradle clean 후 out 의 apk/aab 삭제,
rem    rebuild = clean 후 all)
rem 뒤에 install 을 붙이면 빌드 후 USB 로 연결된 폰에 APK 를 설치합니다 (예: 2_build.bat apk install, 2_build.bat install)
rem (release 는 all 과 같게 취급: 예전 "2_build.bat release" 도 그대로 동작)

set "MODE=%~1"
set "DO_INSTALL=%~2"
if "%MODE%"=="" set "MODE=all"
if /i "%MODE%"=="release" set "MODE=all"
if /i "%MODE%"=="install" (set "MODE=all" & set "DO_INSTALL=install")

rem --- JDK 찾기: JAVA_HOME -> Android Studio 의 jbr -> PATH 의 java ---
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" goto :java_ok
set "JAVA_HOME="
for %%P in ("%ProgramFiles%\Android\Android Studio\jbr" "%LOCALAPPDATA%\Programs\Android Studio\jbr" "%ProgramFiles%\Eclipse Adoptium\jdk-21*" "%ProgramFiles%\Eclipse Adoptium\jdk-17*" "%ProgramFiles%\Microsoft\jdk-21*" "%ProgramFiles%\Microsoft\jdk-17*" "%ProgramFiles%\Java\jdk-21*" "%ProgramFiles%\Java\jdk-17*") do (
    if not defined JAVA_HOME for /d %%D in (%%P) do if exist "%%~D\bin\java.exe" set "JAVA_HOME=%%~D"
)
if not defined JAVA_HOME (
    where java >nul 2>nul || (
        echo [오류] JDK 를 찾지 못했습니다. JDK 17 이상 Temurin 21 등을 설치하거나 JAVA_HOME 을 지정하세요.
        goto :fail
    )
)
:java_ok
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
echo JDK: %JAVA_HOME%

rem --- SDK 위치는 local.properties 의 sdk.dir 를 Gradle 이 읽음 ---
if not exist "local.properties" if not defined ANDROID_HOME (
    echo [오류] local.properties 가 없고 ANDROID_HOME 도 없습니다. SDK 위치를 지정하세요.
    goto :fail
)

if /i "%MODE%"=="all"     (set "TASK=assembleRelease bundleRelease" & set "KIND=both" & set "VARIANT=release" & goto :release)
if /i "%MODE%"=="apk"     (set "TASK=assembleRelease" & set "KIND=apk" & set "VARIANT=release" & goto :release)
if /i "%MODE%"=="aab"     (set "TASK=bundleRelease"   & set "KIND=aab" & set "VARIANT=release" & goto :release)
if /i "%MODE%"=="debug"   (set "TASK=assembleDebug"   & set "KIND=apk" & set "VARIANT=debug"   & goto :run)
if /i "%MODE%"=="clean"   (set "TASK=clean"           & set "KIND=none" & goto :run)
if /i "%MODE%"=="rebuild" (set "TASK=clean assembleRelease bundleRelease" & set "KIND=both" & set "VARIANT=release" & goto :release)
echo [오류] 모드는 all(기본), apk, aab, debug, clean, rebuild 중 하나입니다.
goto :fail

:release
rem signing.properties 가 있으면 Gradle 이 그대로 읽음. 없으면 키 정보를 물어보고 환경변수로만 전달(파일에 저장 안 함).
if exist "signing.properties" goto :run
echo release 서명 정보 입력 (signing.properties 를 만들면 다음부터 묻지 않습니다)
set /p STORE_FILE=키 파일 경로(프로젝트 폴더 기준 또는 전체 경로, / 사용): 
set /p KEY_ALIAS=키 별칭: 
for /f "delims=" %%P in ('powershell -NoProfile -Command "$s=Read-Host 'Store password' -AsSecureString; [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))"') do set "STORE_PASSWORD=%%P"
for /f "delims=" %%P in ('powershell -NoProfile -Command "$s=Read-Host 'Key password' -AsSecureString; [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))"') do set "KEY_PASSWORD=%%P"

:run
echo.
echo === gradlew %TASK% ===
call gradlew.bat %TASK%
if not errorlevel 1 goto :built
rem --- 실패 시 Gradle 데몬을 정리하고 한 번만 재시도 (포트 충돌 등 일시적 오류 대비) ---
echo.
echo 빌드 실패: Gradle 데몬을 종료하고 한 번 더 시도합니다...
call gradlew.bat --stop >nul 2>nul
call gradlew.bat %TASK%
if errorlevel 1 goto :fail
:built

if /i "%KIND%"=="none" (
    if exist out del /q out\*.apk out\*.aab >nul 2>nul
    echo.
    echo clean 완료 ^(out 폴더의 apk/aab 도 지움^).
    goto :end
)
if not exist out mkdir out
if /i "%KIND%"=="aab"  copy /y "app\build\outputs\bundle\%VARIANT%\*.aab" out\ >nul
if /i "%KIND%"=="both" copy /y "app\build\outputs\bundle\%VARIANT%\*.aab" out\ >nul
if /i "%KIND%"=="apk"  copy /y "app\build\outputs\apk\%VARIANT%\*.apk" out\ >nul
if /i "%KIND%"=="both" copy /y "app\build\outputs\apk\%VARIANT%\*.apk" out\ >nul
echo.
echo 완료. out 폴더:
dir /b out
if /i "%DO_INSTALL%"=="install" if /i not "%KIND%"=="aab" call :install
goto :end

:install
set "ADB=adb"
for /f "tokens=1,* delims==" %%A in ('findstr /b "sdk.dir" local.properties') do set "SDKDIR=%%B"
set "SDKDIR=%SDKDIR:\\=\%"
set "SDKDIR=%SDKDIR:\:=:%"
if exist "%SDKDIR%\platform-tools\adb.exe" set "ADB=%SDKDIR%\platform-tools\adb.exe"
for %%F in (out\*.apk) do (
    echo 설치: %%F
    "%ADB%" install -r "%%F"
)
exit /b

:fail
echo.
echo *** 빌드 실패 ***
endlocal
pause
exit /b 1

:end
endlocal
rem pause
