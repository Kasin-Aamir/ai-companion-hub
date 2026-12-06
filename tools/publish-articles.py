# -*- coding: utf-8 -*-
"""Publish 5 project articles to example.com blog via admin API."""
import json
import os
import urllib.request

KEY = os.environ["BLOG_ADMIN_KEY"]  # 不入库，从环境变量取
URL = "https://example.com/api/admin/blog/save"
BASE = "<LOCAL_DIR>/Word/QQbot/articles/published/"

ARTICLES = [
    ("sample-article-1-2026.md", "树洞：一个 AI 陪伴产品，是怎么从论坛「转型」过来的",
     "产品", ["产品", "转型", "AI陪伴"],
     "从论坛转型到 AI 陪伴：两套路由、两套表结构、一批死代码，为什么都留着？"),
    ("sample-article-2-mep-2026.md", "sample-article-2：把视频剪辑台开放成一个文件夹，让 AI 直接改片子",
     "技术", ["剪辑", "协议", "AI协作"],
     "不做人机界面做助手工作台：文件即协议，请求信封 + 回执 + 心跳，让 AI 助手敢改片子。"),
    ("sample-article-3-2026.md", "视频工厂：13 条管线，怎么在一张 6GB 显存的卡上共存",
     "技术", ["视频生成", "显存", "ComfyUI"],
     "ComfyUI、语音、视觉、口型修正四类后端在一张 6GB 卡上互斥共存：显存编排才是真架构。"),
    ("sample-article-4-2026.md", "sample-gateway：一个单机 LLM 网关，是怎么做起来又怎么防住事故的",
     "技术", ["LLM网关", "风控", "计费"],
     "三层洋葱 + 计费单一真源 + 本地信誉库风控，以及一次真实额度盗用事故的复盘。"),
    ("sample-article-5-2026.md", "PhoneChat：把电脑上的模型接到手机，全链路本地跑",
     "技术", ["Android", "本地模型", "桥接"],
     "手机只做界面，模型全在电脑上，局域网直连数据不出门：桥是唯一出口。"),
]


def main():
    for fname, title, cat, tags, summary in ARTICLES:
        with open(BASE + fname, "r", encoding="utf-8") as f:
            content_md = f.read().strip()
        # 标题行去掉，内容从第二段开始（正文里首行就是 H1，正文保留）
        payload = {
            "slug": fname[:-3],
            "title": title,
            "category": cat,
            "tags": ",".join(tags),
            "summary": summary,
            "contentMd": content_md,
            "status": "PUBLISHED",
        }
        req = urllib.request.Request(
            URL,
            data=json.dumps(payload).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "X-Admin-Key": KEY,
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            body = json.loads(resp.read().decode("utf-8"))
        print(fname, "->", body.get("success"), body.get("msg"), "id=", body.get("id"), "slug=", body.get("slug"))


if __name__ == "__main__":
    main()
