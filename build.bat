@echo off
rem ==========================================================================
rem  X DM Translate (io.dsh.xdm) - LSPosed module build script
rem  Runs on the RTX Windows box. Produces out\xdm.apk (signed).
rem  Re-runnable: wipes only build\ ; keeps keystore\debug.keystore so the
rem  signing identity stays stable across rebuilds.
rem ==========================================================================
setlocal
set "HERE=%~dp0"
if "%HERE:~-1%"=="\" set "HERE=%HERE:~0,-1%"
set "SDK=C:\Android"
set "BT=%SDK%\build-tools\35.0.0"
set "JDK=%SDK%\jdk-17.0.20.1+1"
set "PLATFORM=%SDK%\platforms\android-35\android.jar"
set "KEYSTORE=%HERE%\keystore\debug.keystore"
set "JAVA_HOME=%JDK%"
set "PATH=%JDK%\bin;%BT%;%PATH%"

echo === X DM Translate build root: %HERE%
echo === JAVA_HOME=%JAVA_HOME%

rem ---------- 0. toolchain checks ----------
echo [0/9] Checking toolchain
if not exist "%PLATFORM%" (
  echo [ERROR] android.jar not found: %PLATFORM%
  exit /b 1
)
if not exist "%BT%\aapt2.exe" ( echo [ERROR] aapt2.exe not found in %BT% & exit /b 1 )
if not exist "%BT%\zipalign.exe" ( echo [ERROR] zipalign.exe not found in %BT% & exit /b 1 )
if not exist "%BT%\lib\d8.jar" ( echo [ERROR] d8.jar not found in %BT%\lib & exit /b 1 )
if not exist "%BT%\apksigner.bat" ( echo [ERROR] apksigner.bat not found in %BT% & exit /b 1 )
if not exist "%JDK%\bin\javac.exe" ( echo [ERROR] javac.exe not found in %JDK%\bin & exit /b 1 )
if not exist "%JDK%\bin\keytool.exe" ( echo [ERROR] keytool.exe not found in %JDK%\bin & exit /b 1 )
if not exist "%HERE%\AndroidManifest.xml" ( echo [ERROR] AndroidManifest.xml missing & exit /b 1 )
if not exist "%HERE%\assets\xposed_init" ( echo [ERROR] assets\xposed_init missing & exit /b 1 )

rem ---------- 1. clean ----------
echo [1/9] Cleaning build dir
if exist "%HERE%\build" rd /s /q "%HERE%\build"
mkdir "%HERE%\build" >nul 2>nul
mkdir "%HERE%\build\stubs" >nul 2>nul
mkdir "%HERE%\build\classes" >nul 2>nul
mkdir "%HERE%\build\dex" >nul 2>nul
mkdir "%HERE%\out" >nul 2>nul
if not exist "%HERE%\keystore" mkdir "%HERE%\keystore" >nul 2>nul

rem ---------- 2. compile Xposed API stubs (compile only, NOT packaged) ------
echo [2/9] Compiling Xposed API stubs
dir /s /b "%HERE%\stubs\*.java" > "%HERE%\build\stubs.list"
"%JDK%\bin\javac.exe" -source 8 -target 8 -Xlint:-options -encoding UTF-8 ^
  -d "%HERE%\build\stubs" -cp "%PLATFORM%" @"%HERE%\build\stubs.list"
if errorlevel 1 (
  echo [ERROR] javac failed on Xposed stubs
  exit /b 1
)

rem ---------- 3. compile module sources against stubs + android.jar ---------
echo [3/9] Compiling module sources
dir /s /b "%HERE%\src\*.java" > "%HERE%\build\src.list"
"%JDK%\bin\javac.exe" -source 8 -target 8 -Xlint:-options -encoding UTF-8 ^
  -d "%HERE%\build\classes" -cp "%PLATFORM%;%HERE%\build\stubs" @"%HERE%\build\src.list"
if errorlevel 1 (
  echo [ERROR] javac failed on module sources
  exit /b 1
)

rem ---------- 4. dex module classes only (stubs stay out of the apk) -------
echo [4/9] Dexing with d8
"%JDK%\bin\jar.exe" --create --file "%HERE%\build\module.jar" -C "%HERE%\build\classes" .
if errorlevel 1 (
  echo [ERROR] jar of module classes failed
  exit /b 1
)
"%JDK%\bin\java.exe" -cp "%BT%\lib\d8.jar" com.android.tools.r8.D8 ^
  --release --min-api 21 --lib "%PLATFORM%" ^
  --output "%HERE%\build\dex" "%HERE%\build\module.jar"
if errorlevel 1 (
  echo [ERROR] d8 failed
  exit /b 1
)
if not exist "%HERE%\build\dex\classes.dex" (
  echo [ERROR] classes.dex was not produced
  exit /b 1
)

rem ---------- 5. link manifest + assets with aapt2 ------------------------
echo [5/9] Linking resources with aapt2
"%BT%\aapt2.exe" link -o "%HERE%\build\base.apk" ^
  --manifest "%HERE%\AndroidManifest.xml" ^
  -I "%PLATFORM%" -A "%HERE%\assets" --auto-add-overlay
if errorlevel 1 (
  echo [ERROR] aapt2 link failed
  exit /b 1
)

rem ---------- 6. add classes.dex into the apk ----------------------------
echo [6/9] Adding classes.dex to apk
"%JDK%\bin\jar.exe" uf "%HERE%\build\base.apk" -C "%HERE%\build\dex" classes.dex
if errorlevel 1 (
  echo [ERROR] failed to add classes.dex to apk
  exit /b 1
)
"%JDK%\bin\jar.exe" tf "%HERE%\build\base.apk" | findstr /i "^classes.dex$" >nul
if errorlevel 1 (
  echo [ERROR] classes.dex not found inside apk
  exit /b 1
)

rem ---------- 7. zipalign -----------------------------------------------
echo [7/9] Zipaligning
"%BT%\zipalign.exe" -f -p 4 "%HERE%\build\base.apk" "%HERE%\build\aligned.apk"
if errorlevel 1 (
  echo [ERROR] zipalign failed
  exit /b 1
)

rem ---------- 8. debug keystore (kept across builds) --------------------
echo [8/9] Signing (debug keystore)
if not exist "%KEYSTORE%" (
  echo   creating debug keystore: %KEYSTORE%
  "%JDK%\bin\keytool.exe" -genkeypair -v -keystore "%KEYSTORE%" -storetype PKCS12 ^
    -alias androiddebugkey -storepass android -keypass android ^
    -keyalg RSA -keysize 2048 -validity 10000 ^
    -dname "CN=Android Debug,O=Android,C=US"
  if errorlevel 1 (
    echo [ERROR] keytool failed to create debug keystore
    exit /b 1
  )
)
call "%BT%\apksigner.bat" sign ^
  --ks "%KEYSTORE%" --ks-key-alias androiddebugkey ^
  --ks-pass pass:android --key-pass pass:android ^
  --out "%HERE%\out\xdm.apk" "%HERE%\build\aligned.apk"
if errorlevel 1 (
  echo [ERROR] apksigner sign failed
  exit /b 1
)

rem ---------- 9. verify -------------------------------------------------
echo [9/9] Verifying signature and package
call "%BT%\apksigner.bat" verify --print-certs "%HERE%\out\xdm.apk"
if errorlevel 1 (
  echo [ERROR] apksigner verify failed
  exit /b 1
)
"%BT%\aapt2.exe" dump badging "%HERE%\out\xdm.apk" | findstr /i /c:"package:" /c:"application-label"
if errorlevel 1 (
  echo [ERROR] aapt2 dump badging failed
  exit /b 1
)
echo === output:
dir "%HERE%\out\xdm.apk" | findstr /i "xdm.apk"
echo BUILD_OK
exit /b 0
