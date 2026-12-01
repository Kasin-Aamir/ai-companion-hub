#!/bin/bash
# 幽幽一键恢复脚本（部署到服务器 DEPLOY_DIR/rescue-bot.sh）
#
# 用法：
#   bash DEPLOY_DIR/rescue-bot.sh            # 只重启 bot（默认，90% 的情况）
#   bash DEPLOY_DIR/rescue-bot.sh --all      # 连 NapCat 一起重启（QQ 彻底没反应/掉线时）
#
# 说明：
#   - bot 假活（进程在但不回消息）→ 默认模式足够
#   - NapCat 死了（ss 看不到 4100/6099 监听）→ 用 --all
#   - 改过代码后不能用本脚本，必须走完整部署：cd DEPLOY_DIR/qqbot && docker compose up -d --build bot
#     （jar 是 COPY 进镜像的，只 restart 会用旧镜像——2026-12-02 踩过这个坑）

set -u
ALL=0
[ "${1:-}" = "--all" ] && ALL=1

echo "===== 幽幽恢复 $(date '+%F %T') ====="

if [ "$ALL" = 1 ]; then
    echo "[1/3] 重启 NapCat（QQ 协议端）..."
    systemctl restart napcat
    for i in $(seq 1 20); do
        if ss -lnt 2>/dev/null | grep -q ':4100 '; then
            echo "      NapCat 已监听 4100"
            break
        fi
        sleep 2
    done
    ss -lnt 2>/dev/null | grep -E ':4100 |:6099 ' || echo "      ⚠️ NapCat 端口还没起来，检查：systemctl status napcat"
else
    echo "[1/3] 跳过 NapCat（只重启 bot）"
fi

echo "[2/3] 重启 bot 容器..."
docker restart qqbot-bot >/dev/null && echo "      容器已重启"

echo "[3/3] 等待 WS 连上 NapCat（最多 60s）..."
OK=0
for i in $(seq 1 30); do
    if docker logs --since 2m qqbot-bot 2>&1 | grep -q "成功连上 NapCat"; then
        echo "      ✅ 已连上 NapCat"
        OK=1
        break
    fi
    sleep 2
done

echo
echo "===== 结果 ====="
docker ps --format '{{.Names}} | {{.Status}}' | grep -E 'qqbot-bot|qqbot-napcat'
echo "容器重启次数: $(docker inspect qqbot-bot --format '{{.RestartCount}}')"
if [ "$OK" = 0 ]; then
    echo "⚠️ 没看到 WS 连接成功日志，试：bash DEPLOY_DIR/rescue-bot.sh --all"
    echo "   或看日志：docker logs --tail 50 qqbot-bot"
fi
echo "===== 完成 ====="
