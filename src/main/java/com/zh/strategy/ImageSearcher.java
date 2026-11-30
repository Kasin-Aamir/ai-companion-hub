package com.zh.strategy;

import java.util.List;

/**
 * 搜图源的统一抽象。
 *
 * <p>抽成接口是为了让多个图源可以按配置切换或依次尝试，
 * 新增图源不影响调用方。
 */
public interface ImageSearcher {

    List<String> search(String keyword) throws Exception;

    String getName();
}