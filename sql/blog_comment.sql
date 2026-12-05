-- 博客（新增）：example.com v2 访客留言表 blog_comment。
-- 文章评论（target=文章 slug）与留言板（target=''）共用一张表，公开读/写走
-- /api/blog/comments/**（nginx 反代），独立模块不依赖 blog_post，保持博客易拆分。
-- 不执行本 DDL 时功能不炸：BlogCommentController 查询抛错只影响留言 API，不碰 bot 主链路。

CREATE TABLE IF NOT EXISTS `blog_comment` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `target` varchar(64) NOT NULL DEFAULT '' COMMENT '目标：文章 slug；空字符串=留言板',
  `nickname` varchar(40) NOT NULL COMMENT '昵称（空则落"路过的访客"）',
  `content` varchar(300) NOT NULL COMMENT '留言内容（300 字上限）',
  `reply_content` varchar(300) NOT NULL DEFAULT '' COMMENT '管理员回复（每条留言仅一次, 一次性来回）',
  `reply_at` datetime DEFAULT NULL COMMENT '管理员回复时间（非空即不可再回复）',
  `like_count` int NOT NULL DEFAULT 0 COMMENT '点赞数（❤ +1）',
  `ip` varchar(45) NOT NULL DEFAULT '' COMMENT '留言者 IP（仅限频/排查用，API 不下发前端）',
  `hidden` tinyint NOT NULL DEFAULT 0 COMMENT '0=可见 1=已隐藏（写作台留言管理屏蔽）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '留言时间',
  PRIMARY KEY (`id`),
  KEY `idx_target` (`target`, `id`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='博客访客留言表（文章评论+留言板共用）';
