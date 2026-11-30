-- 博客（新增）：example.com 个人博客文章表。
-- 公开读走 /api/blog/**（nginx 反代），管理写走 /api/admin/blog/**（X-Admin-Key）。
-- 不执行本 DDL 时功能不炸：BlogController 查询抛错只影响博客 API，不碰 bot 主链路。

CREATE TABLE IF NOT EXISTS `blog_post` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `slug` varchar(128) NOT NULL COMMENT 'URL 标识（唯一，如 20261106-qqbot-arch）',
  `title` varchar(200) NOT NULL COMMENT '标题',
  `summary` varchar(500) NOT NULL DEFAULT '' COMMENT '摘要（前端列表展示，空则后端从正文提取）',
  `category` varchar(50) NOT NULL DEFAULT '未分类' COMMENT '分类（单选，前端做筛选）',
  `tags` varchar(300) NOT NULL DEFAULT '' COMMENT '标签（CSV，如 "Java,踩坑"）',
  `content_md` mediumtext NOT NULL COMMENT '正文 Markdown',
  `status` varchar(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'PUBLISHED/DRAFT',
  `sticky` tinyint NOT NULL DEFAULT 0 COMMENT '置顶（1=置顶）',
  `view_count` int NOT NULL DEFAULT 0 COMMENT '浏览量',
  `published_at` datetime DEFAULT NULL COMMENT '发布时间（列表按此倒序）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_slug` (`slug`),
  KEY `idx_pub` (`status`,`published_at`),
  KEY `idx_category` (`category`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='博客文章表';
