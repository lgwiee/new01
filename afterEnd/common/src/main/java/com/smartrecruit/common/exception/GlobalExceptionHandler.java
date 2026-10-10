package com.smartrecruit.common.exception;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理器
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理所有未捕获的异常
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error("系统异常：", e);
        return Result.error(ResultCode.ERROR);
    }

    /**
     * 处理运行时异常
     */
    @ExceptionHandler(RuntimeException.class)
    public Result<Void> handleRuntimeException(RuntimeException e) {
        // ── T68/§B-2：数据库异常必须脱敏 ──────────────────────────────
        // 改前的行为（已实测复现）：匿名 POST /api/resume/upload 走到 INSERT 被
        // NOT NULL 拦下，MyBatis 的 DataIntegrityViolationException 是 RuntimeException，
        // 于是被下面那行 `Result.error(e.getMessage())` 原样回给了调用方 ——
        // 响应体里带着**库表名、字段名和整条 SQL**。
        // 这类信息足够让人反推表结构与字段约束，属于典型的"实现细节外泄"。
        //
        // 改法：DB 异常对外只给 500 + 一句人话；**原始细节（含 SQL）只进服务端日志**。
        // 为什么不把 handleRuntimeException 整体改成"一律不回显 message"：
        // 本项目的业务失败（如"简历不存在"、"用户名已被占用"）正是靠
        // RuntimeException 的消息传到前端的，一刀切会把可用性一起砍掉。
        if (isDatabaseError(e)) {
            log.error("数据库异常（原始细节仅记服务端日志，不回显给客户端）：", e);
            return Result.error(ResultCode.ERROR);
        }
        log.error("运行时异常：", e);
        return Result.error(e.getMessage());
    }

    /**
     * 「这是不是数据库 / SQL 异常」的判定（T68/§B-2）。
     *
     * <p><b>为什么用类名判断而不是 {@code instanceof DataAccessException}</b>：
     * {@code org.springframework.dao.DataAccessException} 住在 {@code spring-tx} 里，
     * 而 common 模块的依赖只有 {@code spring-boot-starter-web} + {@code spring-security-core}
     * —— classpath 上没有它。为这一个判断给 common 增加 spring-tx 依赖，
     * 等于把"公共模块的依赖面"无理由扩大（工单 §D.2：不引新依赖）。
     * 这里判定的是<b>框架自己的包名</b>而不是业务逻辑，稳定性由"框架不会改包名"来保证。
     *
     * <p><b>为什么沿着 cause 链找</b>：同一条 SQL 失败在不同层次会被包成不同的类
     * ——MyBatis 抛 {@code PersistenceException}，mybatis-spring 翻成
     * {@code DataAccessException} 子类，最内层是 {@code java.sql.SQLException}。
     * 只看最外层会漏；只看最内层又可能被业务包装盖住，所以整条链都看。
     * {@code depth} 上限是防病态的环形 cause 链把线程拖死。
     */
    private static final String[] DATABASE_EXCEPTION_PACKAGE_PREFIXES = {
            // spring-tx：Spring / MyBatis 把 SQLException 翻译成它的子类（DataIntegrityViolationException 等）
            "org.springframework.dao.",
            // mybatis-spring 自己的包装异常
            "org.mybatis.spring.",
            // MyBatis 原生异常
            "org.apache.ibatis.",
            // MyBatis-Plus 自身异常
            "com.baomidou.mybatisplus."
    };

    private static boolean isDatabaseError(Throwable error) {
        int depth = 0;
        for (Throwable t = error; t != null && depth < 20; t = t.getCause(), depth++) {
            if (t instanceof java.sql.SQLException) {
                return true;
            }
            String className = t.getClass().getName();
            for (String prefix : DATABASE_EXCEPTION_PACKAGE_PREFIXES) {
                if (className.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 处理非法参数异常
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> handleIllegalArgumentException(IllegalArgumentException e) {
        // 只记一行消息、不打堆栈：参数错误是调用方的问题，
        // 打完整堆栈会把日志淹掉，真出故障时反而找不到线索。
        log.warn("参数异常：{}", e.getMessage());
        // 必须带上具体原因。只返回笼统的"请求参数错误"会让前端没法定位
        // 是哪个字段不合法，例如"职位状态只能是 0（下线）或 1（上线）"。
        return Result.error(ResultCode.BAD_REQUEST.getCode(), e.getMessage());
    }

    /**
     * 处理空指针异常
     */
    @ExceptionHandler(NullPointerException.class)
    public Result<Void> handleNullPointerException(NullPointerException e) {
        log.error("空指针异常：", e);
        return Result.error("数据不存在");
    }
}