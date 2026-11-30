package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 博客许愿墙表 blog_wish（example.com v2，公开读写 + 独立模块，不依赖 blog_post） */
@Data
@TableName("blog_wish")
public class BlogWish implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String nickname;
    private String content;
    /** 卡片颜色键：pink/blue/lavender/mint/cream */
    private String color;
    private Integer blessCount;
    private LocalDateTime createdAt;
}
