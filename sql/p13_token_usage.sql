-- LLM token 消耗流水（bot 后台「🪙 Token 消耗」页数据源；AIService.callApi 成功/失败都异步落库）
-- 不执行本 DDL 时功能不炸：写入侧捕获异常静默跳过，后台接口返回空数据 + 提示。
-- 2026-12-07：实测 tokenrhythm 中转返回 usage{prompt_tokens,completion_tokens,total_tokens}，按次记录。

CREATE TABLE IF NOT EXISTS `bot_token_usage` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL DEFAULT 0 COMMENT 'QQ号；0=系统/无归属调用',
  `scene` varchar(32) NOT NULL DEFAULT '' COMMENT '场景：CHAT/POKE/CALL/TOUCH/OFFLINE/PROACTIVE/VISION',
  `model` varchar(96) NOT NULL DEFAULT '' COMMENT '模型名（主模型或视觉模型）',
  `prompt_tokens` int NOT NULL DEFAULT 0 COMMENT '输入 token',
  `completion_tokens` int NOT NULL DEFAULT 0 COMMENT '输出 token（含推理）',
  `reasoning_tokens` int NOT NULL DEFAULT 0 COMMENT '其中推理链 token（reasoning_content）',
  `cached_tokens` int NOT NULL DEFAULT 0 COMMENT '输入中命中前缀缓存的 token',
  `total_tokens` int NOT NULL DEFAULT 0 COMMENT '总 token',
  `duration_ms` int NOT NULL DEFAULT 0 COMMENT '本次 API 调用耗时',
  `input_preview` varchar(200) NOT NULL DEFAULT '' COMMENT '最后一条 user 消息前 80 字（脱敏由 sanitize 前原文截取）',
  `success` tinyint NOT NULL DEFAULT 1 COMMENT '1=成功 0=调用失败',
  `error_msg` varchar(200) NOT NULL DEFAULT '' COMMENT '失败原因摘要',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`created_at`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='LLM 调用 token 流水';
