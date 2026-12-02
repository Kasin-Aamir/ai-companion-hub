-- 日程提醒（新增）：主人说"明早八点叫我起床" → 存库，到点主动消息。
-- 不执行本 DDL 时功能不炸：ReminderService 自动探测表缺失并退回内存兜底（重启即丢，不影响其余功能）。

CREATE TABLE IF NOT EXISTS `bot_reminder` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT '要提醒的QQ号',
  `remind_at` datetime NOT NULL COMMENT '到点时间',
  `content` varchar(500) NOT NULL DEFAULT '' COMMENT '提醒内容',
  `status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENDING/DONE/CANCELLED（SENDING=已抢占待发送，卡超10分钟由扫描回收）',
  `fail_count` int NOT NULL DEFAULT '0' COMMENT '发送连续失败次数（>=3 放弃）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `sent_at` datetime DEFAULT NULL COMMENT '实际发送时间',
  PRIMARY KEY (`id`),
  KEY `idx_due` (`status`,`remind_at`),
  KEY `idx_user` (`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='日程提醒表';
