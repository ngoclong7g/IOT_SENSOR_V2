@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul

set "SCRIPT_DIR=%~dp0"
for %%I in ("%SCRIPT_DIR%..") do set "REPO_DIR=%%~fI"
set "IMG_DIR=%REPO_DIR%\firmware_images"

rem === Tim Simplicity Commander (commander.exe) ===
set "CMD_EXE=%COMMANDER_EXE%"
if not defined CMD_EXE (
  if exist "D:\SiliconLabs\SimplicityStudio\v5\developer\adapter_packs\commander\commander.exe" (
    set "CMD_EXE=D:\SiliconLabs\SimplicityStudio\v5\developer\adapter_packs\commander\commander.exe"
  ) else if exist "C:\SiliconLabs\SimplicityStudio\v5\developer\adapter_packs\commander\commander.exe" (
    set "CMD_EXE=C:\SiliconLabs\SimplicityStudio\v5\developer\adapter_packs\commander\commander.exe"
  ) else (
    for /f "delims=" %%P in ('where commander.exe 2^>nul') do set "CMD_EXE=%%P"
  )
)

if not defined CMD_EXE (
  echo [LOI] Khong tim thay commander.exe cua Simplicity Studio v5.
  echo Hay cai Simplicity Studio v5 hoac dat bien moi truong COMMANDER_EXE tro toi commander.exe.
  if "%~1"=="" pause
  exit /b 1
)

rem === Ho tro chay bang tham so dong lenh: flash_kit.bat [0|1|2|3|all|list] [serialno] ===
if not "%~1"=="" (
  set "ARG=%~1"
  set "SERIAL=%~2"
  if /i "!ARG!"=="list" goto :do_list_cli
  if /i "!ARG!"=="all" goto :do_all_cli
  if "!ARG!"=="0" (call :flash_node 0 "!SERIAL!" & exit /b !ERRORLEVEL!)
  if "!ARG!"=="1" (call :flash_node 1 "!SERIAL!" & exit /b !ERRORLEVEL!)
  if "!ARG!"=="2" (call :flash_node 2 "!SERIAL!" & exit /b !ERRORLEVEL!)
  if "!ARG!"=="3" (call :flash_node 3 "!SERIAL!" & exit /b !ERRORLEVEL!)
  echo Cach dung: %~nx0 [0^|1^|2^|3^|all^|list] [serialno]
  exit /b 1
)

:menu
cls
echo ============================================================
echo   NAP FIRMWARE TU DONG CHO KIT EFR32MG21 (IoT 2026)
echo ============================================================
echo   Commander: %CMD_EXE%
echo.
echo   [1] Kit 1 - I26_01 (BH1750 Anh sang)      [node1.s37]
echo   [2] Kit 2 - I26_02 (MAX31855K Nhiet do)   [node2.s37]
echo   [3] Kit 3 - I26_03 (LM393 Do am dat)      [node3.s37]
echo   [0] Cau 1 - IoT26_LUXT (BH1750+MAX31855K) [node0.s37]
echo   [A] Nap lan luot ca 3 Kit Cau 2 (1 -^> 2 -^> 3)
echo   [L] Kiem tra danh sach board dang cam USB
echo   [Q] Thoat
echo ============================================================
set /p "CHOICE=Chon [1/2/3/0/A/L/Q]: "

if /i "%CHOICE%"=="Q" exit /b 0
if /i "%CHOICE%"=="L" (
  call :list_adapters
  pause
  goto :menu
)
if /i "%CHOICE%"=="A" (
  call :flash_all_interactive
  pause
  goto :menu
)
if "%CHOICE%"=="1" (call :flash_node 1 "" & pause & goto :menu)
if "%CHOICE%"=="2" (call :flash_node 2 "" & pause & goto :menu)
if "%CHOICE%"=="3" (call :flash_node 3 "" & pause & goto :menu)
if "%CHOICE%"=="0" (call :flash_node 0 "" & pause & goto :menu)

echo Lua chon khong hop le.
pause
goto :menu

:do_list_cli
call :list_adapters
exit /b %ERRORLEVEL%

:do_all_cli
call :flash_all_interactive
exit /b %ERRORLEVEL%

:list_adapters
echo.
echo === Danh sach board J-Link dang ket noi ===
"%CMD_EXE%" adapter list | findstr /i "deviceCount serialNumber boardName"
exit /b %ERRORLEVEL%

:flash_all_interactive
echo.
echo === CHE DO NAP LAN LUOT 3 KIT CAU 2 ===
echo Luu y: Moi lan CHI CAM 1 KIT vao cong USB laptop.
for %%N in (1 2 3) do (
  echo.
  echo ------------------------------------------------------------
  echo Chuan bi nap KIT %%N ^(node%%N.s37^). Hay cam DUNG Kit %%N vao USB...
  pause
  call :flash_node %%N ""
  if errorlevel 1 (
    echo [LOI] Nap Kit %%N that bai. Dung quy trinh.
    exit /b 1
  )
  echo [OK] Da nap xong Kit %%N. Hay rut USB Kit %%N truoc khi cam kit tiep theo.
)
echo.
echo === HOAN TAT NAP CA 3 KIT (I26_01, I26_02, I26_03) ===
exit /b 0

:flash_node
set "NODE_ID=%~1"
set "SER=%~2"
set "S37=%IMG_DIR%\node%NODE_ID%\node%NODE_ID%.s37"

if not exist "%S37%" (
  echo [LOI] Khong tim thay file firmware: "%S37%"
  exit /b 1
)

set "SER_ARG="
if not "%SER%"=="" set "SER_ARG=--serialno %SER%"

echo.
echo === [1/3] Kiem tra ket noi board cho node%NODE_ID% ===
"%CMD_EXE%" adapter list | findstr /i "deviceCount serialNumber boardName"

echo.
echo === [2/3] Dang nap %S37% ===
"%CMD_EXE%" flash "%S37%" %SER_ARG%
if errorlevel 1 (
  echo [LOI] Flash that bai! Kiem tra lai cap USB, cong tac AEM hoac chi cam 1 board.
  exit /b 1
)

echo.
echo === [3/3] Dang xac minh (verify) va reset chip ===
"%CMD_EXE%" verify "%S37%" %SER_ARG%
if errorlevel 1 (
  echo [LOI] Verify flash that bai!
  exit /b 1
)

"%CMD_EXE%" device reset %SER_ARG%
if errorlevel 1 (
  echo [CANH BAO] Flash & verify OK nhung reset chip loi, hay bam nut RESET tren board.
  exit /b 1
)

echo.
echo [THANH CONG] Da nap, verify va reset xong node%NODE_ID% (%S37%)!
exit /b 0
