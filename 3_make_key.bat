@echo off
chcp 65001 >nul
setlocal EnableExtensions
cd /d "%~dp0"

rem ===== materialfiles release 키 만들기 (한 번만 실행) =====
rem signing\my-release.jks 와 signing.properties 를 만듭니다. 암호는 무작위로 만들어 signing.properties 에만 저장합니다.
rem 두 파일은 git 이나 메일, 클라우드 공유에 올리지 말고, 따로 안전한 곳에 백업하세요. 키를 잃으면 같은 키로 업데이트할 수 없습니다.

if exist "signing.properties" (
    echo [중단] signing.properties 가 이미 있습니다. 덮어쓰지 않습니다.
    goto :end
)
if exist "signing\my-release.jks" (
    echo [중단] signing\my-release.jks 가 이미 있습니다. 덮어쓰지 않습니다.
    goto :end
)

if defined JAVA_HOME if exist "%JAVA_HOME%\bin\keytool.exe" goto :java_ok
set "JAVA_HOME="
for %%P in ("%ProgramFiles%\Android\Android Studio\jbr" "%LOCALAPPDATA%\Programs\Android Studio\jbr") do (
    if not defined JAVA_HOME if exist "%%~P\bin\keytool.exe" set "JAVA_HOME=%%~P"
)
if not defined JAVA_HOME (
    where keytool >nul 2>nul || (
        echo [오류] keytool 을 찾지 못했습니다. JDK 를 설치하거나 JAVA_HOME 을 지정하세요.
        goto :end
    )
)
:java_ok
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"

for /f "delims=" %%P in ('powershell -NoProfile -Command "-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 24 | ForEach-Object {[char]$_})"') do set "KEYPASS=%%P"
if "%KEYPASS%"=="" (
    echo [오류] 암호를 만들지 못했습니다.
    goto :end
)

if not exist signing mkdir signing
keytool -genkeypair -v -keystore "signing\my-release.jks" -alias myfiles -keyalg RSA -keysize 2048 -validity 10000 -storepass "%KEYPASS%" -keypass "%KEYPASS%" -dname "CN=My Files, O=Personal, C=KR"
if errorlevel 1 (
    echo [오류] 키 생성에 실패했습니다.
    goto :end
)

> signing.properties echo storeFile=signing/my-release.jks
>> signing.properties echo storePassword=%KEYPASS%
>> signing.properties echo keyAlias=myfiles
>> signing.properties echo keyPassword=%KEYPASS%

echo.
echo 만들었습니다: signing\my-release.jks, signing.properties
echo 이제 2_build.bat release 는 암호를 묻지 않습니다.
echo 두 파일을 안전한 곳에 백업하세요. 공유나 git 업로드는 하지 마세요.
echo 주의: 이 키는 debug 키와 달라서, 기존 앱 위에 설치하려면 한 번 삭제 후 설치해야 합니다.

:end
endlocal
pause
