package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 博客访客留言表 blog_comment（example.com v2，公开读写 + 独立模块，不依赖 blog_post） */
@Data
@TableName("blog_comment")
public class BlogComment implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    /** 目标：文章 slug；空字符串=留言板 */
    private String target;
    private String nickname;
    private String content;
    /** 管理员回复内容（空串=未回复）；每条留言仅一次，一次性来回 */
    private String replyContent;
    /** 管理员回复时间（非空即不可再回复） */
    private LocalDateTime replyAt;
    private Integer likeCount;
    /** 留言者 IP（仅限频/排查用，API 不下发前端） */
    private String ip;
    /** 0=可见 1=已隐藏 */
    private Integer hidden;
    private LocalDateTime createdAt;
}
