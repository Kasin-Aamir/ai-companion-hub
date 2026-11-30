-- 好感度变化流水（记忆树 WebUI 曲线数据源；RedisStateManager.applyChange 成功时异步写入）
-- 不执行本 DDL 时功能不炸：写入侧自动探测表缺失并静默跳过，其余不受影响。

CREATE TABLE IF NOT EXISTS `bot_state_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `affection` int NOT NULL COMMENT '变更后好感度（0-10000）',
  `delta` int NOT NULL DEFAULT '0' COMMENT '本次增量',
  `kind` varchar(48) NOT NULL DEFAULT '' COMMENT '变更通道（AffectionPolicy.Kind）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '变更时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='好感度变化流水';
