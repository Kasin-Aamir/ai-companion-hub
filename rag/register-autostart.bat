@echo off
REM Register QQbot RAG (local, Plan B) as a Windows scheduled task so it survives logoff/reboot.
REM Task Scheduler launches it outside any shell session (bat started from a tool session gets killed).
schtasks /create /sc onlogon /tn "QQbotRagLocal" /tr "\"<LOCAL_DIR>\Word\QQbot\rag\start-home-b.bat\"" /f
schtasks /run /tn "QQbotRagLocal"
