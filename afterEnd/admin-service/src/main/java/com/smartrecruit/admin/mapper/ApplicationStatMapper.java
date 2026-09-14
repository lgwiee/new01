package com.smartrecruit.admin.mapper;

import com.smartrecruit.admin.dto.SourceStatRow;
import com.smartrecruit.admin.dto.StatusStatRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 漏斗分析的数据访问（T16/P3）。
 *
 * <p>只管<b>读</b> {@code application} 表：投递的写入归 match-service，
 * 这里只负责把它统计出来。六个服务共用一个 {@code smart_resume} 库，
 * 管理端要聚合数据时直读是既有做法（见 AdminController 头注释）。
 *
 * <p><b>为什么"通过/拒绝/进行中"的状态码要当参数传进来，不写死在 SQL 里：</b>
 * 状态字典只有 {@code ApplicationStatus} 一处定义。SQL 里出现 {@code 'INTERVIEWING'}
 * 这种字面量就是第二处，将来加一个状态、或者改一个码，漏改一处就会出现
 * "漏斗的通过率和列表页显示的状态对不上"这种最难查的 bug。
 */
@Mapper
public interface ApplicationStatMapper {

    /**
     * 各状态的条数 + 平均停留小时数。
     *
     * <p>漏斗的每一档计数、以及回给外部的 {@code rawGroupByStatus}，都由这一条查询产出 ——
     * 验收要求"漏斗数字与 {@code GROUP BY status} 完全一致"，靠的就是"同源"而不是"两边算得一样"。
     */
    @Select("SELECT status AS status, COUNT(*) AS cnt, "
            + "AVG(TIMESTAMPDIFF(HOUR, status_changed_at, NOW())) AS avg_hours "
            + "FROM application GROUP BY status")
    List<StatusStatRow> statByStatus();

    /** 投递总数。 */
    @Select("SELECT COUNT(*) FROM application")
    int countAll();

    /**
     * 各来源渠道的总数 / 进面试数 / 被拒数 / 进行中数。
     *
     * @param passedCodes   算"通过"的状态码（当前 = 面试中、已offer）
     * @param rejectedCodes 算"被拒"的状态码（当前 = 已拒绝）
     * @param progressCodes 算"进行中"的状态码（当前 = 待投递、已投递、已查看）
     */
    @Select({"<script>",
            "SELECT source AS source, COUNT(*) AS cnt,",
            " SUM(CASE WHEN status IN",
            "   <foreach item='code' collection='passedCodes' open='(' separator=',' close=')'>#{code}</foreach>",
            " THEN 1 ELSE 0 END) AS passed_cnt,",
            " SUM(CASE WHEN status IN",
            "   <foreach item='code' collection='rejectedCodes' open='(' separator=',' close=')'>#{code}</foreach>",
            " THEN 1 ELSE 0 END) AS rejected_cnt,",
            " SUM(CASE WHEN status IN",
            "   <foreach item='code' collection='progressCodes' open='(' separator=',' close=')'>#{code}</foreach>",
            " THEN 1 ELSE 0 END) AS progress_cnt",
            " FROM application GROUP BY source",
            "</script>"})
    List<SourceStatRow> statBySource(@Param("passedCodes") List<String> passedCodes,
                                     @Param("rejectedCodes") List<String> rejectedCodes,
                                     @Param("progressCodes") List<String> progressCodes);
}
