-- rag-ingestion / rag-retrieval 权威元数据（MySQL 8）
-- 向量索引在 Qdrant，本库不存 embedding。
CREATE DATABASE IF NOT EXISTS qqbot_rag
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE qqbot_rag;

CREATE TABLE IF NOT EXISTS rag_document (
  id            VARCHAR(64)  NOT NULL,
  title         VARCHAR(255) NOT NULL DEFAULT '',
  source        VARCHAR(512) NOT NULL DEFAULT '',
  tenant        VARCHAR(64)  NOT NULL DEFAULT 'public',
  visibility    VARCHAR(32)  NOT NULL DEFAULT 'public',
  version       INT          NOT NULL DEFAULT 1,
  content_hash  VARCHAR(64)  NOT NULL DEFAULT '',
  status        VARCHAR(32)  NOT NULL DEFAULT 'ready',
  deleted       TINYINT(1)   NOT NULL DEFAULT 0,
  created_at    DATETIME     NOT NULL,
  updated_at    DATETIME     NOT NULL,
  PRIMARY KEY (id),
  KEY idx_doc_tenant (tenant),
  KEY idx_doc_status (status),
  KEY idx_doc_hash (content_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rag_chunk (
  id            VARCHAR(120) NOT NULL,
  doc_id        VARCHAR(64)  NOT NULL,
  ordinal       INT          NOT NULL DEFAULT 0,
  text          MEDIUMTEXT   NOT NULL,
  content_hash  VARCHAR(64)  NOT NULL DEFAULT '',
  PRIMARY KEY (id),
  KEY idx_chunk_doc (doc_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rag_task (
  id           VARCHAR(36)  NOT NULL,
  type         VARCHAR(32)  NOT NULL DEFAULT 'ingest',
  doc_id       VARCHAR(64)  NOT NULL DEFAULT '',
  status       VARCHAR(32)  NOT NULL DEFAULT 'pending',
  detail       VARCHAR(512) NOT NULL DEFAULT '',
  error        TEXT         NULL,
  created_at   DATETIME     NOT NULL,
  started_at   DATETIME     NULL,
  finished_at  DATETIME     NULL,
  PRIMARY KEY (id),
  KEY idx_task_status (status),
  KEY idx_task_doc (doc_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rag_index_state (
  `key`        VARCHAR(64)  NOT NULL,
  value        VARCHAR(128) NOT NULL DEFAULT '',
  updated_at   DATETIME     NOT NULL,
  PRIMARY KEY (`key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rag_candidate (
  id          VARCHAR(36)  NOT NULL,
  content     MEDIUMTEXT   NOT NULL,
  source      VARCHAR(255) NOT NULL DEFAULT '',
  status      VARCHAR(32)  NOT NULL DEFAULT 'pending',
  note        VARCHAR(512) NOT NULL DEFAULT '',
  created_at  DATETIME     NOT NULL,
  PRIMARY KEY (id),
  KEY idx_candidate_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
