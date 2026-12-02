# Build the RAG corpus staging dir from repo files (idempotent).
# The corpus is a COPY of source docs; ingestion derives doc_id from the relative path,
# so keep the layout stable or you will create duplicate documents.
#
# Why a staging dir: ingest_dir.py hashes the relative path into doc_id and the .sql
# files are not an accepted upload format, so DDLs are copied as .txt.
#
# Usage:  powershell -NoProfile -ExecutionPolicy Bypass -File rag/scripts/prepare-corpus.ps1
$ErrorActionPreference = "Stop"

$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$corpus = Join-Path $repo "data\rag\corpus"

# source (relative to repo) -> staging path (ASCII only! cmd/GBK pitfalls)
$map = @(
    @{ src = "PROJECT_STRUCTURE.md";            dst = "project/PROJECT_STRUCTURE.md" },
    @{ src = "AGENTS.md";                       dst = "project/AGENTS.md" },
    @{ src = "DOCS.md";                         dst = "project/DOCS.md" },

    @{ src = "rules/overview.md";               dst = "rules/overview.md" },
    @{ src = "rules/common_rule.md";            dst = "rules/common-rule.md" },
    @{ src = "rules/knowledge_pitfall.md";      dst = "rules/knowledge-pitfall.md" },
    @{ src = "rules/start_rule.md";             dst = "rules/start-rule.md" },
    @{ src = "rules/end_rule.md";               dst = "rules/end-rule.md" },
    @{ src = "rules/agent_share.md";            dst = "rules/agent-share.md" },

    @{ src = "deploy/部署手册.md";                dst = "deploy/deploy-guide.md" },
    @{ src = "deploy/服务器加固与反代方案.md";      dst = "deploy/server-hardening.md" },

    @{ src = "articles/juejin-02-affection.md"; dst = "articles/juejin-affection.md" },
    @{ src = "articles/juejin-03-memory.md";    dst = "articles/juejin-memory.md" },
    @{ src = "articles/zhihu-02-affection.md";  dst = "articles/zhihu-affection.md" },
    @{ src = "articles/published/cyber-maid.md";        dst = "articles/cyber-maid.md" },
    @{ src = "articles/published/ai-script-story.md";   dst = "articles/ai-script-story.md" },

    @{ src = "schema.sql";                      dst = "schema/schema.txt" },
    @{ src = "sql/qqbot_schema.sql";            dst = "schema/qqbot-schema.txt" },
    @{ src = "sql/p2_memory_weight.sql";        dst = "schema/memory-weight.txt" },
    @{ src = "sql/p10_reminder.sql";            dst = "schema/reminder.txt" },
    @{ src = "sql/p11_state_log.sql";           dst = "schema/state-log.txt" },
    @{ src = "sql/p12_achievement.sql";         dst = "schema/achievement.txt" }
)

$ok = 0; $miss = 0
foreach ($m in $map) {
    $src = Join-Path $repo ($m.src -replace "/", "\")
    if (-not (Test-Path $src)) { Write-Output ("MISS  {0}" -f $m.src); $miss++; continue }
    $dst = Join-Path $corpus ($m.dst -replace "/", "\")
    $dstDir = Split-Path $dst -Parent
    if (-not (Test-Path $dstDir)) { New-Item -ItemType Directory -Path $dstDir -Force | Out-Null }
    Copy-Item $src $dst -Force
    $ok++
}
Write-Output ("corpus ready: copied={0} missing={1} -> {2}" -f $ok, $miss, $corpus)
if ($miss -gt 0) { exit 1 }
