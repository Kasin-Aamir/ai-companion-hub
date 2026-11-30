# -*- coding: utf-8 -*-
"""
服务器 bot-config.json 热更工具（internal-tool，2026-11-07 沉淀自 B5 修复批）。

用途：绕开 deploy.bat step5（整体覆盖服务器配置）的坑，对服务器在役配置做单键/多键热更新。
原理：GET /api/admin/load 拿全量 -> 合并待改键 -> POST /api/admin/save 全量写回（save 是全量
      覆盖写，必须基于 load 的最新全量，否则会把其他键清丢）-> 回读复核。

用法（在服务器上跑，走 127.0.0.1 免暴露）：
    python3 server-config-hotpatch.py <adminKey> key1=value1 key2=value2
    例：python3 server-config-hotpatch.py $AK blogFeedIntervalMinutes=30 greetingEnabled=true

注意：
- adminKey 取自服务器 DEPLOY_DIR/qqbot/bot-config.json（也可 ssh grep），禁止写进任何提交物；
- 值全部是字符串（bot-config.json 的约定），布尔也写 "true"/"false"；
- 仅改内存配置+落盘，热生效不用重启；部署批次清 Redis 后 bot:state:* 防重键会重置属预期。
"""
import json
import sys
import urllib.request

BASE = "http://127.0.0.1:8080/api/admin"


def req(path, method="GET", data=None, admin_key=""):
    url = "%s%s?adminKey=%s" % (BASE, path, admin_key)
    r = urllib.request.Request(url, method=method)
    body = None
    if data is not None:
        body = json.dumps(data, ensure_ascii=False).encode("utf-8")
        r.add_header("Content-Type", "application/json;charset=UTF-8")
    with urllib.request.urlopen(r, body, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    admin_key = sys.argv[1]
    patch = {}
    for kv in sys.argv[2:]:
        if "=" not in kv:
            print("SKIP 非法参数（缺 =）: %s" % kv)
            continue
        k, v = kv.split("=", 1)
        patch[k.strip()] = v.strip()
    if not patch:
        sys.exit(1)

    cur = req("/load", admin_key=admin_key)
    if not isinstance(cur, dict):
        print("FAIL: load 返回非字典")
        sys.exit(1)
    changed = {k: v for k, v in patch.items() if cur.get(k) != v}
    if not changed:
        print("NO-CHANGE: 服务器已是目标值")
        return
    cur.update(patch)
    res = req("/save", method="POST", data=cur, admin_key=admin_key)
    back = req("/load", admin_key=admin_key)
    print("SAVE:", json.dumps(res, ensure_ascii=False))
    print("VERIFY:", json.dumps({k: back.get(k) for k in patch}, ensure_ascii=False))
    if res.get("success") and all(back.get(k) == v for k, v in patch.items()):
        print("DONE keys:", ",".join(changed))
    else:
        sys.exit(2)


if __name__ == "__main__":
    main()
