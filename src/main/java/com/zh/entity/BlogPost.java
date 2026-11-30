package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 博客文章表 blog_post（example.com 个人博客，公开读 + admin 写） */
@Data
@TableName("blog_post")
public class BlogPost implements Serializable {

    private static final long serialVersionUID = 1L;

    /* status 合法值 */
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_DRAFT = "DRAFT";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String slug;
    private String title;
    private String summary;
    private String category;
    /** 标签 CSV（如 "Java,踩坑"） */
    private String tags;
    private String contentMd;
    private String status;
    private Integer sticky;
    private Integer viewCount;
    private LocalDateTime publishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
