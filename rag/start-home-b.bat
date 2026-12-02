@echo off
setlocal
cd /d "%~dp0.."
if not exist "rag\.env.b" (
  echo [rag] missing rag\.env.b - copy rag\.env.b.example first
  exit /b 1
)
for /f "usebackq eol=# tokens=1,* delims==" %%a in ("rag\.env.b") do (
  if not "%%a"=="" set "%%a=%%b"
)
if "%RAG_RETRIEVAL_HOST%"=="" set "RAG_RETRIEVAL_HOST=127.0.0.1"
if "%RAG_INGESTION_PORT%"=="" set "RAG_INGESTION_PORT=8101"
if "%RAG_RETRIEVAL_PORT%"=="" set "RAG_RETRIEVAL_PORT=8100"
REM 2026-12-03: absolute python path required - PATH python is WorkBuddy bundled 3.13 without deps.
REM Keep this file ASCII-only: cmd.exe decodes as GBK, UTF-8 bytes (incl. CJK paths) break parsing.
REM Use %LOCALAPPDATA% so the non-ASCII user folder name never appears in this file.
set "RAG_PYTHON=%LOCALAPPDATA%\Programs\Python\Python312\python.exe"
if not exist "%RAG_PYTHON%" (
  echo [rag] python not found: %RAG_PYTHON%
  exit /b 1
)
REM Crash-restart loop: exit -> wait 10s -> start again (self-heals port conflicts too).
REM Single instance: the logon autostart (pythonw + rag/scripts/rag-autostart.pyw) may
REM already own the port - starting a second loop only fights over the Qdrant dir lock.
netstat -ano | findstr /c:":%RAG_RETRIEVAL_PORT% " | findstr /i "LISTENING" >nul
if not errorlevel 1 (
  echo [rag] already running on port %RAG_RETRIEVAL_PORT% - nothing to do
  exit /b 0
)
:loop
"%RAG_PYTHON%" -m rag.dev_server --ingestion-port %RAG_INGESTION_PORT% --retrieval-port %RAG_RETRIEVAL_PORT% --retrieval-host %RAG_RETRIEVAL_HOST% >> "rag\start-home-b.log" 2>&1
echo [rag] dev_server exited, restart in 10s...
timeout /t 10 /nobreak >nul
goto loop
