package com.smartrecruit.admin.mapper;

import com.smartrecruit.admin.dto.DailyTrendRow;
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
    // ------------------------------------------------------------------
    // T60 / E4：时间维度
    //
    // 所有区间一律「含起不含止」（>= from AND < to）。这样相邻的两周/两天
    // 不会把边界那一刻重复计一次，也不会漏掉 —— 用 BETWEEN（两端都含）就会重复计。
    // 边界值由 Java 侧用 LocalDate 算好再传进来，SQL 不做日期运算，
    // 免得数据库会话时区与 JVM 时区不一致时悄悄错位。
    // ------------------------------------------------------------------

    /** 区间内的新增投递数（按 {@code created_at}）。 */
    @Select("SELECT COUNT(*) FROM application "
            + "WHERE created_at >= #{from} AND created_at < #{to}")
    int countCreatedBetween(@Param("from") String from, @Param("to") String to);

    /**
     * 区间内的状态变化按<b>当前状态</b>分组（按 {@code status_changed_at}）。
     *
     * <p>与漏斗的 {@link #statByStatus()} 唯一的区别就是多了一个时间窗；
     * 除了时间条件，两条 SQL 的形状完全一致 —— 这样"周报里的各档计数"与
     * "漏斗里的各档计数"才是同源的，不会两套算法各算一套。
     */
    @Select("SELECT status AS status, COUNT(*) AS cnt, "
            + "AVG(TIMESTAMPDIFF(HOUR, status_changed_at, NOW())) AS avg_hours "
            + "FROM application "
            + "WHERE status_changed_at >= #{from} AND status_changed_at < #{to} "
            + "GROUP BY status")
    List<StatusStatRow> statByStatusBetween(@Param("from") String from, @Param("to") String to);

    /**
     * 按天的新增投递数（按 {@code created_at}）。
     *
     * <p><b>为什么用 {@code DATE_FORMAT} 而不是 {@code DATE()}：</b>
     * Java 侧是用 {@code LocalDate.toString()}（{@code yyyy-MM-dd}）去对齐日期的，
     * 而 {@code DATE()} 返回的是 JDBC 的 {@code DATE} 类型 —— 它落到 {@code String}
     * 字段上长什么样取决于驱动版本（可能是 {@code 2026-09-17}，也可能带时间部分），
     * 一旦格式不一致，按日期查表就会全部 miss，趋势图会静默变成一条全 0 的直线。
     * 用 {@code DATE_FORMAT} 把格式在 SQL 侧钉死，这个隐患就从根上没了。
     */
    @Select("SELECT DATE_FORMAT(created_at, '%Y-%m-%d') AS `day`, COUNT(*) AS cnt "
            + "FROM application "
            + "WHERE created_at >= #{from} AND created_at < #{to} "
            + "GROUP BY DATE_FORMAT(created_at, '%Y-%m-%d') ORDER BY `day`")
    List<DailyTrendRow> dailyCreatedBetween(@Param("from") String from, @Param("to") String to);

    /**
     * 按天的状态变化数 / 进面试数 / 被拒数（按 {@code status_changed_at}）。
     *
     * <p>状态码依旧当参数传进来，理由见本文件头：状态字典只有
     * {@code ApplicationStatus} 一处定义，SQL 里出现字面量就是第二处真相。
     */
    @Select({"<script>",
            "SELECT DATE_FORMAT(status_changed_at, '%Y-%m-%d') AS `day`, COUNT(*) AS cnt,",
            " SUM(CASE WHEN status IN",
            "   <foreach item='code' collection='passedCodes' open='(' separator=',' close=')'>#{code}</foreach>",
            " THEN 1 ELSE 0 END) AS passed_cnt,",
            " SUM(CASE WHEN status IN",
            "   <foreach item='code' collection='rejectedCodes' open='(' separator=',' close=')'>#{code}</foreach>",
            " THEN 1 ELSE 0 END) AS rejected_cnt",
            " FROM application",
            " WHERE status_changed_at >= #{from} AND status_changed_at &lt; #{to}",
            " GROUP BY DATE_FORMAT(status_changed_at, '%Y-%m-%d') ORDER BY `day`",
            "</script>"})
    List<DailyTrendRow> dailyStatusChangedBetween(@Param("from") String from,
                                                  @Param("to") String to,
                                                  @Param("passedCodes") List<String> passedCodes,
                                                  @Param("rejectedCodes") List<String> rejectedCodes);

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
