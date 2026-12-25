@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
cd /d "%~dp0"

echo ==================================================
echo    UPLOAD PROYEK SIPGN POP KE GITHUB
echo ==================================================
echo.

:: Cari git di PATH atau lokasi instalasi umum di Windows
set "GIT_CMD=git"
where git >nul 2>nul
if errorlevel 1 (
    if exist "C:\Program Files\Git\cmd\git.exe" (
        set "GIT_CMD=C:\Program Files\Git\cmd\git.exe"
    ) else if exist "%LOCALAPPDATA%\Programs\Git\cmd\git.exe" (
        set "GIT_CMD=%LOCALAPPDATA%\Programs\Git\cmd\git.exe"
    ) else (
        echo [!] Git belum terinstall di komputer ini.
        echo     Silakan download & install dari: https://git-scm.com/download/win
        echo     Lalu jalankan ulang file upload_github.bat ini.
        echo.
        pause
        exit /b 1
    )
)

echo [1/5] Menggunakan Git:
"%GIT_CMD%" --version
echo.

:: Pastikan repo git sudah diinisialisasi
if not exist ".git" (
    echo [2/5] Menginisialisasi repository Git baru...
    "%GIT_CMD%" init -b main
) else (
    echo [2/5] Repository Git sudah ada.
)
echo.

:: Pastikan identitas git user sudah diisi
for /f "delims=" %%i in ('"%GIT_CMD%" config user.name') do set "GIT_NAME=%%i"
for /f "delims=" %%i in ('"%GIT_CMD%" config user.email') do set "GIT_EMAIL=%%i"
if "%GIT_NAME%"=="" (
    set /p "GIT_NAME=Masukkan nama GitHub Anda: "
    "%GIT_CMD%" config user.name "!GIT_NAME!"
)
if "%GIT_EMAIL%"=="" (
    set /p "GIT_EMAIL=Masukkan email GitHub Anda: "
    "%GIT_CMD%" config user.email "!GIT_EMAIL!"
)

:: Cek remote origin
set "REMOTE_URL="
for /f "delims=" %%i in ('"%GIT_CMD%" remote get-url origin 2^>nul') do set "REMOTE_URL=%%i"
if "%REMOTE_URL%"=="" (
    echo.
    echo [!] Remote repository GitHub belum diatur.
    set /p "REMOTE_URL=Tempel URL repo GitHub (contoh https://github.com/user/SipgnApp.git): "
    if "!REMOTE_URL!"=="" (
        echo [!] URL kosong. Dibatalkan.
        pause
        exit /b 1
    )
    "%GIT_CMD%" remote add origin "!REMOTE_URL!"
)
echo Remote origin: !REMOTE_URL!
echo.

:: Stage file sesuai .gitignore
echo [3/5] Menambahkan file (file sensitif & build otomatis diabaikan .gitignore)...
"%GIT_CMD%" add -A
"%GIT_CMD%" status -s
echo.

set /p "COMMIT_MSG=Masukkan pesan commit (Enter untuk 'Update SIPGN POP V.2.0'): "
if "%COMMIT_MSG%"=="" set "COMMIT_MSG=Update SIPGN POP V.2.0"

echo.
echo [4/5] Membuat commit...
"%GIT_CMD%" commit -m "%COMMIT_MSG%"
if errorlevel 1 (
    echo [i] Tidak ada perubahan baru untuk di-commit.
)
echo.

:: Pastikan nama branch adalah main
"%GIT_CMD%" branch -M main

echo [5/5] Mengunggah (push) ke GitHub...
"%GIT_CMD%" push -u origin main
if errorlevel 1 (
    echo.
    echo [!] Push gagal. Pastikan:
    echo     - Repo GitHub sudah dibuat dan URL benar
    echo     - Anda sudah login Git / memakai Personal Access Token
    echo     - Jika repo GitHub sudah berisi file README/LICENSE, jalankan:
    echo       "%GIT_CMD%" pull origin main --rebase
    echo.
    pause
    exit /b 1
)

echo.
echo ==================================================
echo    SELESAI! Proyek berhasil di-upload ke GitHub.
echo ==================================================
pause
