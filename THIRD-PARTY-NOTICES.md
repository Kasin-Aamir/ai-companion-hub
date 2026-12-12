# 第三方组件与授权说明

本项目自身以 MIT 发布（见 `LICENSE`）。下列第三方组件按各自许可证分发，使用/再分发时请保留其版权与许可声明。

## 前端（`src/main/resources/static/lib/`）

| 组件 | 许可证 | 说明 |
|---|---|---|
| Vue 3（`vue.global.prod.js`） | MIT | 后台页面框架 |
| Element Plus（`element-plus*.js/.css`） | MIT | UI 组件库 |
| Apache ECharts（`echarts.min.js`） | Apache-2.0 | 后台统计图表 |
| marked（`marked.min.js`） | MIT | Markdown 渲染 |

## 后端（Maven 依赖）

| 组件 | 许可证 |
|---|---|
| Spring Boot / Spring Framework | Apache-2.0 |
| MyBatis-Plus | Apache-2.0 |
| Java-WebSocket | MIT |
| OkHttp | Apache-2.0 |
| Lombok | MIT |
| MySQL Connector/J | GPL-2.0 + Universal FOSS Exception |

完整依赖树以 `pom.xml` 为准，可用 `mvn dependency:tree` 查看。

## 需要你自己确认的部分

- `data/workflows/` 里的 ComfyUI 工作流引用了具体的模型文件名与节点参数，模型权重本身不在本仓库内，请自行确认所用模型的授权。
- 语音功能依赖的 GPT-SoVITS、edge-tts 属于外部项目/服务，授权与使用条款以其官方说明为准。
- 仓库内不包含任何人物肖像、真人照片或第三方音色素材。