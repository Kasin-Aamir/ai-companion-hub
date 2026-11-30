package com.zh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.BlogPost;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BlogPostMapper extends BaseMapper<BlogPost> {
}
