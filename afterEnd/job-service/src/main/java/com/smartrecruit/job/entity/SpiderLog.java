package com.smartrecruit.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 采集日志表。url_hash 为 source_url 的 MD5，用作入库去重指纹。
 * status：1=成功入库，0=重复跳过。
 */
@Data
@TableName("spider_log")
public class SpiderLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("url_hash")
    private String urlHash;

    @TableField("url")
    private String url;

    /** 1=成功入库，0=重复 */
    @TableField("status")
    private Integer status;

    @TableField("created_at")
    private LocalDateTime createdAt;

    public SpiderLog() {
    }

    public SpiderLog(String urlHash, String url, Integer status) {
        this.urlHash = urlHash;
        this.url = url;
        this.status = status;
        this.createdAt = LocalDateTime.now();
    }
}
