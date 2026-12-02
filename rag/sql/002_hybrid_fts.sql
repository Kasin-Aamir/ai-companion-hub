-- 混合检索（2026-12-02）：rag_chunk.text 建 ngram 全文索引，作为向量召回之外的第二路。
-- ngram（默认 2-gram）让中文无需分词器也能 FULLTEXT；MySQL 8 内置，无需插件。
--
-- 注意：MySQL 8 不支持 ADD INDEX IF NOT EXISTS，重复执行会报
-- "Duplicate key name 'ft_chunk_text'"——说明索引已建好，忽略即可。

USE qqbot_rag;

ALTER TABLE rag_chunk
  ADD FULLTEXT INDEX ft_chunk_text (text) WITH PARSER ngram;
