-- token 流水加「推理 / 缓存」拆分（2026-12-07 晚）
-- 背景：实测 tokenrhythm 返回 usage.completion_tokens_details.reasoning_tokens 与
--       usage.prompt_tokens_details.cached_tokens。completion 大头是推理链而非可见输出，
--       不拆开看会误判「她写了 800 字」。
-- 迁移脚本：MySQL 5.7 不支持 ADD COLUMN IF NOT EXISTS，重复执行会报 1060，属预期。

ALTER TABLE `bot_token_usage`
  ADD COLUMN `reasoning_tokens` int NOT NULL DEFAULT 0 COMMENT '其中推理链 token（reasoning_content）' AFTER `completion_tokens`,
  ADD COLUMN `cached_tokens` int NOT NULL DEFAULT 0 COMMENT '输入中命中前缀缓存的 token' AFTER `reasoning_tokens`;
