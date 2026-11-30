-- 成就解锁记录（游戏化层；GamificationService 检测达成后写入并 QQ 推送）
-- 不执行本 DDL 时功能不炸：自动探测表缺失，成就/任务整体静默停用，其余不受影响。

CREATE TABLE IF NOT EXISTS `bot_achievement` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `code` varchar(48) NOT NULL COMMENT '成就代号（AchievementCatalog 定义）',
  `unlocked_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '解锁时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_code` (`user_id`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='成就解锁记录';
