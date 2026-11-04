package com.smartrecruit.common.exception;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.common.result.ResultCode;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器
 *
 * <h3>T170：这里只负责"回什么 code"，HTTP 状态码由 {@code ResultStatusAdvice} 统一对齐</h3>
 * 本类的方法签名一律是 {@code Result<Void>}，<b>不</b>在方法上挂 {@code @ResponseStatus}、
 * 也<b>不</b>返回 {@code ResponseEntity} —— 因为 {@code common} 里有一个全局的
 * {@code ResponseBodyAdvice}（{@code ResultStatusAdvice}）会把 body 里的 code 翻成 HTTP 状态。
 * 好处是"同一个 code 只有一个出处"：控制器直接 return 的 {@code Result.error(429, ...)}
 * 和这里抛出来再兜住的异常，走的是同一条映射规则，不会出现"异常是 404、控制器是 200"的双口径。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理所有未捕获的异常
     *
     * <p><b>T170 提醒</b>：本方法挂在 {@code Exception.class} 上，优先级<b>最低</b>，
     * 任何更具体的处理器（404/405/415/400…）都会被优先选中。
     * 反过来说，新增的 4xx 处理器如果没写对，症状就是"又回到这里变成 500"，
     * 所以验收里专门有一条"不存在路径必须是 404 而不是 500"。
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error("系统异常：", e);
        return Result.error(ResultCode.ERROR);
    }

    /**
     * 业务失败（带业务码）→ 原样回该码（T171）。
     *
     * <p><b>改前的样子</b>：{@code throw new RuntimeException("简历不存在")} 落到下面
     * {@link #handleRuntimeException}，被 {@code Result.error(e.getMessage())} 兜成
     * <b>code=500</b> —— 文案是对的（"简历不存在"），码是错的（等于告诉监控"服务器坏了"）。
     *
     * <p><b>为什么这里不写 HTTP 状态</b>：与 T170 一致 —— 方法只决定 body.code，
     * 状态码由 {@code ResultStatusAdvice} 按同一张表翻译（602→401、700→404…）。
     * 这样 Feign / {@code /internal/**} 通道能照旧拿 200+code，不因为这个 handler 而失去豁免。
     *
     * <p><b>为什么只记一行 warning、不打堆栈</b>：这是<b>可预期的业务结果</b>，
     * 不是故障。打完整堆栈会把真故障的线索淹掉（与 {@code handleIllegalArgumentException} 同一套理由）。
     * 消息文本进日志是安全的：它来自服务端自己的文案或参数校验，不是用户原样输入。
     */
    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusinessException(BusinessException e) {
        log.warn("业务失败：code={}, message={}", e.getCode(), e.getMessage());
        return Result.error(e.getCode(), e.getMessage());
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
        // 还有一批业务失败是靠 RuntimeException 的消息传到前端的，
        // 一刀切会把可用性一起砍掉。
        // （T171 起"简历不存在"这类已经改用 BusinessException 由上面那个处理器接，
        //   但这里仍有 CollectorClient 之类的消息型 RuntimeException，保留原行为。）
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

    // ==================================================================================
    // 以下为 T170 新增：把"协议层 4xx"从 500 里分出来
    //
    // 改前的事实（T170 实测）：这四类请求全都回 HTTP 200 + code 500 ——
    //   GET  /api/resume/34/parse-status（路径不存在）
    //   POST /api/resume/status/34      （方法不允许）
    //   GET  /api/job/search?page=abc   （参数类型不符）
    //   POST /api/resume/upload         （不是 multipart 请求）
    // 它们全被 handleException(Exception.class) 接住，日志里还各打一份完整堆栈 ——
    // 而"客户端把 URL 拼错了"这件事，既不是服务端错误，也不该让人去翻堆栈。
    //
    // 一律 log.warn 一行、不打堆栈：这四类都是调用方的问题，
    // 打完整堆栈只会把真故障的线索淹掉（与 handleIllegalArgumentException 同一套理由）。
    // ==================================================================================

    /**
     * 未知路径 → {@code code=404} + HTTP 404（T170 的核心一条）。
     *
     * <p><b>为什么是两个类</b>：Spring 6.1（Boot 3.2）里静态资源未命中抛
     * {@code NoResourceFoundException}（默认的 {@code ResourceHttpRequestHandler} 挂在 {@code /**} 上）；
     * 若哪天把 {@code spring.web.resources.add-mappings} 关掉，
     * 则改由 {@code DispatcherServlet} 在找不到 handler 时抛 {@code NoHandlerFoundException}。
     * 两个都接住，才不依赖某个配置项的取值 —— 因为"路径不存在"本身跟怎么配置静态资源无关。
     *
     * <p>文案固定为「接口不存在」，<b>不回显请求路径之外的任何东西</b>：
     * 未知路径往往是扫描器打进来的，把 Spring 的原始消息（含可用的 handler 列表）回过去
     * 等于免费送一份接口清单。
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public Result<Void> handleNoHandlerFound(Exception e) {
        log.warn("接口不存在：{}", e.getMessage());
        return Result.error(ResultCode.NOT_FOUND.getCode(), "接口不存在");
    }

    /**
     * 方法不允许 → {@code code=405} + HTTP 405。
     *
     * <p>实测样本：{@code POST /api/resume/status/34}（该端点只接受 GET）。
     * 改前它被兜成 500 —— 但"这个 URL 是对的，只是方法用错了"跟"服务器坏了"是两件事，
     * 前者调用方改一行就能好，后者只能等服务端。
     *
     * <p>消息里带上允许的方法（{@code e.getSupportedHttpMethods()}）：
     * 这条**不泄露**任何东西——405 的语义本来就要求告诉对方"你该用哪个方法"，
     * HTTP 规范里 {@code Allow} 响应头就是干这个的，所以这里既写进消息、也补上响应头
     * （RFC 9110 §15.5.6：405 必须能让人知道该用哪个方法；头给机器看，消息给人看）。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupported(HttpRequestMethodNotSupportedException e,
                                                HttpServletResponse response) {
        log.warn("请求方法不支持：method={}，supported={}", e.getMethod(), e.getSupportedHttpMethods());
        String supported = e.getSupportedHttpMethods() == null ? ""
                : e.getSupportedHttpMethods().toString().replace("[", "").replace("]", "");
        if (!supported.isEmpty()) {
            response.setHeader("Allow", supported);
        }
        String message = supported.isEmpty()
                ? "请求方法不支持：" + e.getMethod()
                : "请求方法不支持：" + e.getMethod() + "，该接口只接受 " + supported;
        return Result.error(405, message);
    }

    /**
     * 媒体类型不支持 → {@code code=415} + HTTP 415。
     *
     * <p>典型样本：带 {@code Content-Type: text/plain} 打一个 {@code @RequestBody} 的 JSON 接口。
     * 回 415 而不是 500，前端才知道"要改成 application/json"，
     * 而不是看着"服务器内部错误"去猜。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public Result<Void> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        log.warn("媒体类型不支持：contentType={}，supported={}", e.getContentType(), e.getSupportedMediaTypes());
        return Result.error(415, "不支持的 Content-Type：" + e.getContentType()
                + "，请使用 application/json");
    }

    /**
     * 参数校验失败（{@code @Valid} / {@code @Validated} 打在 @RequestBody 或表单对象上）→ 400。
     *
     * <p><b>为什么只回第一条字段错误</b>：一次回全部错误，前端要么全弹出来（一屏十几个红条），
     * 要么只显示第一条 —— 那不如服务端就只给第一条，省得两边各挑一次、挑出不一样的。
     * 顺序取 Bean Validation 的声明顺序（{@code getFieldErrors()} 已按字段名稳定排序），
     * 同一条请求连续调两次拿到的是同一句话。
     */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public Result<Void> handleBindException(BindException e) {
        FieldError first = e.getBindingResult().getFieldError();
        String message = first == null
                ? ResultCode.BAD_REQUEST.getMessage()
                : "参数校验失败：" + first.getField() + " " + first.getDefaultMessage();
        log.warn("参数校验失败：{}", message);
        return Result.error(ResultCode.BAD_REQUEST.getCode(), message);
    }

    /**
     * 缺必填请求参数（{@code @RequestParam(required=true)} 没传）→ 400。
     *
     * <p>注意与 404 的区别：参数缺失是"URL 对、参数没给全"，路径本身是存在的。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParameter(MissingServletRequestParameterException e) {
        log.warn("缺少请求参数：{}（类型 {}）", e.getParameterName(), e.getParameterType());
        return Result.error(ResultCode.BAD_REQUEST.getCode(),
                "缺少必填参数：" + e.getParameterName());
    }

    /**
     * 参数类型不符（{@code ?page=abc} 而接收方是 int）→ 400。
     *
     * <p>实测样本：{@code GET /api/job/search?page=abc} 改前是 200 + code 500。
     * 把"期望的类型"写进消息里，是因为这类错误九成来自前端拼串，
     * 少一句话对方就得再去翻一次接口文档。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        Class<?> required = e.getRequiredType();
        log.warn("参数类型不符：name={} value={} requiredType={}",
                e.getName(), e.getValue(), required == null ? "null" : required.getSimpleName());
        return Result.error(ResultCode.BAD_REQUEST.getCode(),
                "参数类型不正确：" + e.getName()
                        + (required == null ? "" : "，应为 " + required.getSimpleName()));
    }

    /**
     * 上传缺 part / 请求根本不是 multipart → 400。
     *
     * <p>两个类一起接：{@code MissingServletRequestPartException} 是"是 multipart，但少了 file 这段"；
     * {@code MultipartException}（消息 {@code Current request is not a multipart request}）
     * 是"压根不是 multipart"，实测 {@code POST /api/resume/upload} 不带文件时走的是后者（改前 500）。
     * 对调用方来说这是同一件事：<b>该给的文件没给</b>，所以两个都翻成 400，文案分开写清楚。
     */
    @ExceptionHandler({MissingServletRequestPartException.class, MultipartException.class})
    public Result<Void> handleMissingPart(Exception e) {
        log.warn("上传缺少文件/不是 multipart 请求：{}", e.getMessage());
        if (e instanceof MissingServletRequestPartException part) {
            return Result.error(ResultCode.BAD_REQUEST.getCode(),
                    "缺少上传文件：" + part.getRequestPartName());
        }
        return Result.error(ResultCode.BAD_REQUEST.getCode(),
                "请用 multipart/form-data 上传文件（缺少文件字段）");
    }

    /**
     * 请求体不可读（JSON 语法错、字段类型对不上）→ 400。
     *
     * <p><b>为什么不回显 {@code e.getMessage()}</b>：改前实测这条消息是
     * {@code JSON parse error: Unexpected character ('b' (code 98)): was expecting double-quote ...} ——
     * 里面带着 Jackson 的类名与解析位置。这属于实现细节外泄（与 T68 数据库异常脱敏同一套判断），
     * 而调用方真正需要知道的只有"body 不是合法 JSON"。
     *
     * <p>服务端日志里也只记一行 {@code e.getMostSpecificCause()}，不打堆栈：
     * 语法错误是客户端问题，堆栈没有任何诊断价值。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体无法解析：{}", e.getMostSpecificCause().getMessage());
        return Result.error(ResultCode.BAD_REQUEST.getCode(), "请求体格式不正确，请检查是否为合法 JSON");
    }
}
