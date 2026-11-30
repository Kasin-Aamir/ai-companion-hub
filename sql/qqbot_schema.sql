-- MySQL dump 10.13  Distrib 8.0.34, for Win64 (x86_64)
--
-- Host: localhost    Database: qqbot
-- ------------------------------------------------------
-- Server version	8.0.34

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Table structure for table `bot_achievement`
--

DROP TABLE IF EXISTS `bot_achievement`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bot_achievement` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `code` varchar(48) NOT NULL COMMENT '成就代号（AchievementCatalog 定义）',
  `unlocked_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '解锁时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_code` (`user_id`,`code`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='成就解锁记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `bot_memory`
--

DROP TABLE IF EXISTS `bot_memory`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bot_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键自增',
  `user_id` bigint NOT NULL COMMENT '用户QQ号',
  `mem_type` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '记忆类型: event/fact_user/promise/self_flag',
  `content` text COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '记忆内容',
  `tags` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '标签,英文逗号分隔(如: 熬夜,代码)',
  `importance` tinyint NOT NULL DEFAULT '3' COMMENT '重要程度 1-5',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `archived` tinyint NOT NULL DEFAULT '0' COMMENT '归档标记: 0=正常 1=已归档(压缩清理用,不物理删除)',
  `weight` int NOT NULL DEFAULT '50' COMMENT '记忆权重，用进废退',
  `last_access_time` datetime DEFAULT NULL COMMENT '最近一次被召回的时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_archived_importance` (`user_id`,`archived`,`importance`),
  KEY `idx_user_tags` (`user_id`,`tags`),
  KEY `idx_created_at` (`created_at`),
  KEY `idx_user_archived` (`user_id`,`archived`)
) ENGINE=InnoDB AUTO_INCREMENT=116 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI长期记忆表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `bot_reminder`
--

DROP TABLE IF EXISTS `bot_reminder`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bot_reminder` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT '要提醒的QQ号',
  `remind_at` datetime NOT NULL COMMENT '到点时间',
  `content` varchar(500) NOT NULL DEFAULT '' COMMENT '提醒内容',
  `status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/DONE/CANCELLED',
  `fail_count` int NOT NULL DEFAULT '0' COMMENT '发送连续失败次数（>=3 放弃）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `sent_at` datetime DEFAULT NULL COMMENT '实际发送时间',
  PRIMARY KEY (`id`),
  KEY `idx_due` (`status`,`remind_at`),
  KEY `idx_user` (`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='日程提醒表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `bot_state_log`
--

DROP TABLE IF EXISTS `bot_state_log`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bot_state_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `affection` int NOT NULL COMMENT '变更后好感度（0-10000）',
  `delta` int NOT NULL DEFAULT '0' COMMENT '本次增量',
  `kind` varchar(48) NOT NULL DEFAULT '' COMMENT '变更通道（AffectionPolicy.Kind）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '变更时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='好感度变化流水';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `chat_log`
--

DROP TABLE IF EXISTS `chat_log`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `chat_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `role` varchar(20) NOT NULL COMMENT 'user 或 assistant',
  `content` text NOT NULL COMMENT '聊天内容',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`create_time`)
) ENGINE=InnoDB AUTO_INCREMENT=983 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `memory_summary`
--

DROP TABLE IF EXISTS `memory_summary`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `memory_summary` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT 'QQ号',
  `summary_text` text NOT NULL COMMENT '记忆总结',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`create_time`)
) ENGINE=InnoDB AUTO_INCREMENT=5 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

-- Dump completed on 2026-11-05  5:16:07
