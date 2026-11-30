package com.zh.service;

/** 留言拒绝（限频/敏感词/外链/重复/内容非法），message 即给用户看的友好提示 */
public class CommentRejectException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CommentRejectException(String userMsg) {
        super(userMsg);
    }
}
