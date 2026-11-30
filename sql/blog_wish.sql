-- 博客（新增）：example.com v2 许愿墙表 blog_wish。
-- 公开读/写走 /api/blog/wishes/**（nginx 反代），独立模块不依赖 blog_post，保持博客易拆分。
-- 不执行本 DDL 时功能不炸：BlogWishController 查询抛错只影响许愿墙 API，不碰 bot 主链路。

CREATE TABLE IF NOT EXISTS `blog_wish` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `nickname` varchar(40) NOT NULL COMMENT '昵称（空则落"匿名小纸条"）',
  `content` varchar(200) NOT NULL COMMENT '愿望内容（200 字上限）',
  `color` varchar(16) NOT NULL DEFAULT 'pink' COMMENT '卡片颜色键(pink/blue/lavender/mint/cream)',
  `bless_count` int NOT NULL DEFAULT 0 COMMENT '祝福数（悬停点小樱花 +1）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '许愿时间',
  PRIMARY KEY (`id`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='博客许愿墙表';
