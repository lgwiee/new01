package com.smartrecruit.job.budget;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import java.time.LocalDate;

/**
 * 每日额度账本的 Mapper（T147；T168 起所有行锁都<b>带平台</b>）。
 *
 * <h3>为什么行锁 SQL 写在这里，而不是靠 MyBatis-Plus 的 update</h3>
 * {@code SELECT ... FOR UPDATE} 是「预占」不超支的**唯一**保证：
 * 两个线程同时读到 148/150、都以为自己还剩 2 页可用的经典竞态，
 * 只能靠"事务内先锁住这一行"来消除。MyBatis-Plus 的 Wrapper API 表达不了
 * {@code FOR UPDATE}，所以这里显式写注解 SQL，让锁的语义在代码里看得见。
 *
 * <h3>{@code ensureRow} 为什么要 ON DUPLICATE KEY UPDATE id = id</h3>
 * 新的一天第一次采集时，账本里<b>还没有这一行</b>；没有行就没有东西可锁，
 * {@code SELECT ... FOR UPDATE} 会返回 null，两个并发线程都会走"新建"分支，
 * 第二个撞唯一键报错（而不是被拒绝）。先幂等插入一行再锁，就把这个窗口堵死了。
 *
 * <h3>T168：为什么每个方法的 where 里都必须有 platform</h3>
 * 唯一键已经是 {@code (user_id, budget_date, platform)}，同一个 user 同一天会有三行。
 * 少写一个 {@code platform = ?} 的后果分两种，都很糟糕：
 * <ul>
 *   <li>{@code selectForUpdate} → <b>TooManyResultsException</b>（查询返回 3 行），
 *       所有采集提交直接 500；</li>
 *   <li>{@code ensureRow} 的 ON DUPLICATE 命中语义没错（唯一键含平台），
 *       但锁的范围会变成"索引区间"，把另外两个平台的预占也一起堵住 ——
 *       于是"三平台互不影响"这条验收在并发下静默失效。</li>
 * </ul>
 */
@Mapper
public interface CrawlDailyBudgetMapper extends BaseMapper<CrawlDailyBudget> {

    /**
     * 幂等确保 (user_id, budget_date, platform) 这一行存在。
     *
     * <p>{@code id = id} 是"什么都不改"的惯用写法：命中唯一键时不做任何列更新，
     * 但语句仍会持有该行的锁直到事务结束 —— 这正是我们想要的。
     */
    @Insert("INSERT INTO crawl_daily_budget (user_id, budget_date, platform, list_pages_used, detail_pages_used) "
            + "VALUES (#{userId}, #{budgetDate}, #{platform}, 0, 0) "
            + "ON DUPLICATE KEY UPDATE id = id")
    int ensureRow(@Param("userId") Long userId,
                  @Param("budgetDate") LocalDate budgetDate,
                  @Param("platform") String platform);

    /**
     * 锁定并读取某平台当天账本。<b>必须在事务内调用</b>，事务结束锁才释放。
     *
     * @return null 表示该行不存在（调用方应先 {@link #ensureRow}）
     */
    @Select("SELECT * FROM crawl_daily_budget "
            + "WHERE user_id = #{userId} AND budget_date = #{budgetDate} AND platform = #{platform} FOR UPDATE")
    CrawlDailyBudget selectForUpdate(@Param("userId") Long userId,
                                     @Param("budgetDate") LocalDate budgetDate,
                                     @Param("platform") String platform);

    /** 不带锁读取（给"查剩余额度"这类展示用，不参与判定）。 */
    @Select("SELECT * FROM crawl_daily_budget "
            + "WHERE user_id = #{userId} AND budget_date = #{budgetDate} AND platform = #{platform}")
    CrawlDailyBudget selectByUserAndDate(@Param("userId") Long userId,
                                        @Param("budgetDate") LocalDate budgetDate,
                                        @Param("platform") String platform);

    /** 对账用：读取某一天的全部账本行（只读，不加锁；含各平台）。 */
    @Select("SELECT * FROM crawl_daily_budget WHERE budget_date = #{date}")
    java.util.List<CrawlDailyBudget> selectByDate(@Param("date") LocalDate date);

    /** 预占：已用 += n（在持有行锁的事务内调用）。行 id 已定位到具体平台，无需再带 platform。 */
    @Update("UPDATE crawl_daily_budget "
            + "SET list_pages_used = list_pages_used + #{listPages}, "
            + "    detail_pages_used = detail_pages_used + #{detailPages} "
            + "WHERE id = #{id}")
    int increase(@Param("id") Long id,
                 @Param("listPages") int listPages,
                 @Param("detailPages") int detailPages);

    /**
     * 结算退回差额。
     *
     * <p>{@code GREATEST(..., 0)} 不是防御性冗余：额度表可能被人工清零、
     * 或历史脏数据导致 used 小于差额。没有这个下限，一次退回就会把 used 写成负数，
     * 而负数的表现是"额度越用越多"，比超支更难发现。
     */
    @Update("UPDATE crawl_daily_budget "
            + "SET list_pages_used = GREATEST(list_pages_used - #{listPages}, 0), "
            + "    detail_pages_used = GREATEST(detail_pages_used - #{detailPages}, 0) "
            + "WHERE id = #{id}")
    int decrease(@Param("id") Long id,
                 @Param("listPages") int listPages,
                 @Param("detailPages") int detailPages);
}
