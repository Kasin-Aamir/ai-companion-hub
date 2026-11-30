package com.zh.strategy;

import java.util.List;

/**
 * 统一的图片搜索引擎接口
 */
public interface ImageSearcher {
    /**
     * 执行搜索并返回候选图片直链（按相关度排序，可能为空）
     */
    List<String> search(String keyword) throws Exception;

    /**
     * 获取搜索引擎名称（用于日志排查）
     */
    String getName();
}