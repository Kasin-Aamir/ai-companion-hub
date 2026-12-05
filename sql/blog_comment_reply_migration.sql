-- 线上升级：给已有 blog_comment 表加「管理员回复」列。
-- 一次性来回：reply_at 非空即视为已回复，后端拒绝再次回复；用户端不提供回复入口。
-- 执行方式（服务器 MySQL，用 rag 或 qqbot 账号按需）：
--   mysql -h127.0.0.1 -u<user> -p<password> qqbot < sql/blog_comment_reply_migration.sql
-- 重复执行会报 Duplicate column，属正常（说明已升级过）。

ALTER TABLE `blog_comment`
  ADD COLUMN `reply_content` varchar(300) NOT NULL DEFAULT '' COMMENT '管理员回复（每条留言仅一次, 一次性来回）' AFTER `content`,
  ADD COLUMN `reply_at` datetime DEFAULT NULL COMMENT '管理员回复时间（非空即不可再回复）' AFTER `reply_content`;
