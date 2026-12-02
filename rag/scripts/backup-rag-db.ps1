# Daily backup for the local RAG knowledge base (Plan B, all-local).
# Backs up: MySQL rag metadata (rag_document / rag_chunk / ...) + Qdrant embedded vectors.
# Credentials are read from rag/.env.b (never hardcoded here - this file is in git).
# Keep 14 days; older snapshots are pruned.
$ErrorActionPreference = "Continue"

$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent   # rag/scripts -> repo root
$envFile = Join-Path $repo "rag\.env.b"
$backupDir = Join-Path $repo "data\rag\backups"
$logFile = Join-Path $repo "rag\backup-rag-db.log"

function Log([string]$msg) {
    $line = "{0} {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $msg
    Add-Content -Path $logFile -Value $line -Encoding UTF8
}

if (-not (Test-Path $envFile)) { Log "FATAL missing $envFile"; exit 1 }
if (-not (Test-Path $backupDir)) { New-Item -ItemType Directory -Path $backupDir -Force | Out-Null }

# --- parse RAG_DB_URL (mysql+pymysql://user:pass@host:port/db) ---
$dbUrl = (Get-Content $envFile | Where-Object { $_ -match "^RAG_DB_URL=" } | Select-Object -First 1)
if (-not $dbUrl) { Log "FATAL RAG_DB_URL not found in .env.b"; exit 1 }
$dbUrl = $dbUrl.Substring("RAG_DB_URL=".Length)
if ($dbUrl -notmatch "://([^:]+):([^@]*)@([^:/]+):(\d+)/([^?]+)") {
    Log "FATAL cannot parse RAG_DB_URL"; exit 1
}
$dbUser = $Matches[1]; $dbPass = $Matches[2]; $dbHost = $Matches[3]; $dbPort = $Matches[4]; $dbName = $Matches[5]

# --- locate mysqldump (next to the running mysqld, else PATH) ---
$mysqlDump = (Get-Command mysqldump -ErrorAction SilentlyContinue).Source
if (-not $mysqlDump) {
    # the service PathName looks like: "D:\...\bin\mysqld mysql8"  (no .exe suffix!)
    $svc = Get-CimInstance Win32_Service | Where-Object { $_.Name -like "*mysql*" } | Select-Object -First 1
    if ($svc -and $svc.PathName -match '^"?(.+?mysqld)(?:\.exe)?[\s"]') {
        $candidate = Join-Path (Split-Path $Matches[1] -Parent) "mysqldump.exe"
        if (Test-Path $candidate) { $mysqlDump = $candidate }
    }
}
if (-not $mysqlDump) {
    # last resort: common install locations
    foreach ($root in @("C:\Program Files\MySQL", "C:\ProgramData\MySQL", "<LOCAL_DIR>\MySQL8")) {
        if (Test-Path $root) {
            $hit = Get-ChildItem $root -Recurse -Filter "mysqldump.exe" -ErrorAction SilentlyContinue |
                   Select-Object -First 1
            if ($hit) { $mysqlDump = $hit.FullName; break }
        }
    }
}
if (-not $mysqlDump) { Log "FATAL mysqldump not found"; exit 1 }

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"

# --- 1) MySQL dump ---
# Use cmd redirection on purpose: PowerShell's own > writes UTF-16LE and would corrupt the dump,
# and Start-Process breaks when the env has case-duplicated vars (HTTPS_PROXY vs https_proxy).
$sqlFile = Join-Path $backupDir ("qqbot_rag_b-{0}.sql" -f $stamp)
$errFile = Join-Path $env:TEMP "rag-dump-err.txt"
$cmdLine = '"{0}" -u{1} -p{2} -h{3} -P{4} --single-transaction --default-character-set=utf8mb4 {5} > "{6}" 2> "{7}"' -f `
           $mysqlDump, $dbUser, $dbPass, $dbHost, $dbPort, $dbName, $sqlFile, $errFile
& cmd.exe /c $cmdLine
$exit = $LASTEXITCODE
if ($exit -eq 0) {
    $size = (Get-Item $sqlFile).Length
    Log ("mysql dump ok -> {0} ({1} bytes)" -f (Split-Path $sqlFile -Leaf), $size)
} else {
    $err = (Get-Content $errFile -Raw -ErrorAction SilentlyContinue)
    Log "mysql dump FAILED exit=$exit err=$err"
}

# --- 2) Qdrant embedded vectors (best effort: files are locked while the service runs) ---
$qdrantDir = Join-Path $repo "data\rag\qdrant-bge"
if (Test-Path $qdrantDir) {
    $qTarget = Join-Path $backupDir ("qdrant-{0}" -f $stamp)
    try {
        New-Item -ItemType Directory -Path $qTarget -Force | Out-Null
        Get-ChildItem $qdrantDir -Recurse -File | Where-Object { $_.Name -ne ".lock" } | ForEach-Object {
            $rel = $_.FullName.Substring($qdrantDir.Length).TrimStart("\")
            $dest = Join-Path $qTarget $rel
            $destDir = Split-Path $dest -Parent
            if (-not (Test-Path $destDir)) { New-Item -ItemType Directory -Path $destDir -Force | Out-Null }
            try { Copy-Item $_.FullName $dest -Force -ErrorAction Stop } catch { }
        }
        Log ("qdrant snapshot -> {0}" -f (Split-Path $qTarget -Leaf))
    } catch {
        Log "qdrant snapshot error: $($_.Exception.Message)"
    }
}

# --- 3) prune snapshots older than 14 days ---
Get-ChildItem $backupDir -Directory -Filter "qdrant-*" | Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-14) } |
    ForEach-Object { Remove-Item $_.FullName -Recurse -Force -ErrorAction SilentlyContinue }
Get-ChildItem $backupDir -File -Filter "qqbot_rag_b-*.sql" | Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-14) } |
    ForEach-Object { Remove-Item $_.FullName -Force -ErrorAction SilentlyContinue }

Log "backup finished"
