# 服务管家（svcpanel）

幽幽本地服务的图形控制台，替代 `start-all.bat` 的按键菜单，界面风格与「密码管家」一致
（Tkinter + ttkbootstrap flatly 主题）。

## 运行

- 桌面「服务管家」快捷方式（指向 `pythonw.exe svcpanel.pyw`）
- 或 `pythonw tools\service-panel\svcpanel.pyw`
- 依赖：`pip install ttkbootstrap`（本机已装）

## 功能

- 7 个服务卡片：RAG 知识库、GPT-SoVITS、ComfyUI、frpc、桌宠 Pet、NapCat、本地 bot
- 每 5 秒自动探测端口/进程，状态徽标（运行中 / 已停止）
- 单服务「启动 / 停止」；RAG 与 ComfyUI 带「打开页面」
- 「一键启动算力」= frpc + SoVITS + ComfyUI + 桌宠（与 `start-all.bat` 的 `[a]` 同口径，不拉 bot/NapCat）
- 停止高风险服务（bot / RAG / frpc）会二次确认
- 侧栏按「全部服务 / 服务器依赖 / 本地调试」过滤，顶部支持搜索
- 侧栏「关于」在右侧主区域打开说明页（不弹新窗口），「← 返回总览」或点分类切回

关闭窗口不会停止服务：每个服务仍在自己的控制台窗口里运行。

## 实现要点

- 状态：端口用 socket 探测，frpc/桌宠用一次 PowerShell 进程查询（`CREATE_NO_WINDOW`，不闪窗）
- 启停命令与 `start-all.bat` 保持一致；`cmd /c start "" /D <dir> cmd /c <inner>` 启动独立窗口
- **RAG 例外**（2026-12-03）：走 `pythonw + rag/scripts/rag-autostart.pyw`（无控制台窗口、崩溃 10s 自愈）；
  停止时会**先杀 pythonw 守护再杀 8100 的 PID**——只杀 python 的话守护会在 10 秒后把它拉回来。
- 线程 → UI 只走 `queue.Queue` + 主线程轮询（Tk 非线程安全，禁止 worker 直接 `after`）
- 拖拽窗口时只裁剪显示，停手 70ms 后再按最终宽度重排（列表/换行），避免每像素重排
- 换行宽度按每行文字区实际宽度计算（各行按钮数量不同）
- GBK/CRLF 约束只约束 `.bat`；本文件是 UTF-8 Python 源码