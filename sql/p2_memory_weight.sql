-- P2 树状长期记忆：用进废退（PLAN §2.3）
-- 执行前提：bot_memory 表已存在（V3 之前版本创建）。
-- 不执行本 DDL 时功能不炸：代码自动探测 weight 列缺失并退回旧版 importance+created_at 排序（PLAN §2.6）。

ALTER TABLE bot_memory
  ADD COLUMN weight INT NOT NULL DEFAULT 50 COMMENT '记忆权重，用进废退',
  ADD COLUMN last_access_time DATETIME NULL COMMENT '最近一次被召回的时间',
  ADD INDEX idx_user_archived (user_id, archived);
