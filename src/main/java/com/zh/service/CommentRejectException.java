package com.zh.service;

/**
 * 评论被拒绝时抛出的业务异常。
 *
 * <p>单独定义类型而非复用通用异常，是为了让上层能精确区分「内容不合规」
 * 与「系统故障」，从而给出不同的用户提示。
 */
public class CommentRejectException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CommentRejectException(String userMsg) {
        super(userMsg);
    }
}
