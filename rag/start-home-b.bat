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
python -m rag.dev_server --ingestion-port %RAG_INGESTION_PORT% --retrieval-port %RAG_RETRIEVAL_PORT% --retrieval-host %RAG_RETRIEVAL_HOST%
