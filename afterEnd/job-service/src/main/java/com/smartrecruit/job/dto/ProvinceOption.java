package com.smartrecruit.job.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * T191：{@code /api/job/filter-options} 里 {@code provinces} 数组的一个元素。
 *
 * <p>形状固定为 {@code {"name":"广东省","cities":["广州","深圳","东莞"]}} ——
 * 前端三级标签条第一行渲染 {@code name}，第二行渲染 {@code cities}。
 *
 * <p>用普通 DTO + Lombok getter 而不是 Java record：本项目所有响应 DTO 都走
 * {@code @Data}，Jackson 序列化字段名由 getter 保证，不依赖「Jackson 版本是否
 * 原生支持 record」这个前提。无参构造是给缓存反序列化留下的（Redis 里存的是
 * 序列化后的 FilterOptionsResponse，读回来要能重建这个对象）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProvinceOption {

    /** 省级行政区全称，例：广东省 / 北京市 / 内蒙古自治区。 */
    private String name;

    /**
     * 该省下**库里实际出现过岗位**的城市名。可能为空数组（该省暂无数据），
     * 前端据此提示「暂无在招岗位」而不是渲染一行空气泡。
     *
     * <p>刻意不预置「将来可能采到」的城市：表里每一条都应该能在库里指出一条实测数据。
     */
    private List<String> cities;
}
