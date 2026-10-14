package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.enums.NotificationType;
import com.smartrecruit.match.dto.FeedbackRequest;
import com.smartrecruit.match.entity.Notification;
import com.smartrecruit.match.mapper.NotificationMapper;
import com.smartrecruit.match.mapper.SysUserMapper;
import com.smartrecruit.match.service.FeedbackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/**
 * 问题反馈的实现（T78 ②，方案甲）。
 *
 * <p><b>落库形状</b>（工单 §0-1 拍板的"方案甲"）：
 * <pre>
 * notification
 *   user_id  = 管理员 id        ← 收件人（**不是**提交者！提交者只出现在正文里）
 *   type     = FEEDBACK_SUBMITTED
 *   biz_type = FEEDBACK
 *   biz_id   = 本次提交的毫秒时间戳
 *   title    = 用户反馈 · &lt;类型&gt; · 来自 &lt;昵称&gt;
 *   content  = 用户原文（≤500，**逐字存，不截断**）
 * </pre>
 *
 * <p><b>⚠️ biz_id 的语义借用（答辩必须能解释）</b>：{@code biz_id} 在 T67 的原始语义是
 * "业务主键"（当时是 {@code application.id}），并且是
 * {@code uk_notify_idem (user_id,type,biz_type,biz_id)} 幂等键的第四段。
 * 反馈没有业务主键（本单不许建表），所以这里<b>借用毫秒时间戳当去重值</b>：
 * 它保证的只是"同一个管理员不会因为同一次提交收到两行"。
 * 代价说清楚：<b>它不能用来"点通知跳到那条反馈"</b>（没有那条记录可跳）。
 *
 * <p><b>为什么正文放 content、元信息放 title</b>：{@code content} 只有 500 字符，
 * 如果把"谁提的 + 类型 + 正文"拼在一起，用户写满 500 字时就必须截断正文 ——
 * 而工单明确要求"别静默截断"。拆开放之后，正文与库列等宽，逐字可存。
 *
 * <p><b>为什么不给提交者也回一条通知</b>：反馈是"用户 → 管理员"的单向动作，
 * 用户自己知道自己提了什么；再塞一条只会把对方的通知列表灌满。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FeedbackServiceImpl implements FeedbackService {

    /**
     * 允许的反馈类型白名单。
     *
     * <p>用白名单而不是"任意字符串"：类型会进通知标题，
     * 放任自流的话"用户反馈 · &lt;span onclick=...&gt; · 来自 X"这类值会先入库、再靠渲染层兜底 ——
     * 那是把安全责任推给下一个读它的人。
     */
    public static final List<String> ALLOWED_TYPES = Arrays.asList("功能建议", "使用问题", "数据问题", "其他");

    /** 与 {@code notification.content varchar(500)} 严格一致的字符数上限。 */
    private static final int CONTENT_MAX = 500;
    private static final int TITLE_MAX = 120;

    /** 兜底类型：前端下拉正常不会走到这里，但 API 直接调用时给了空值也不该报错。 */
    private static final String DEFAULT_TYPE = "其他";

    private final NotificationMapper notificationMapper;
    private final SysUserMapper sysUserMapper;

    @Override
    public int submit(FeedbackRequest request, Long userId, String username) {
        if (userId == null) {
            throw new IllegalArgumentException("未登录，无法提交反馈");
        }
        if (request == null) {
            throw new IllegalArgumentException("反馈内容不能为空");
        }

        String type = resolveType(request.getType());
        String content = requireContent(request.getContent());

        String from = normalizeUsername(username, userId);

        List<Long> adminIds = sysUserMapper.selectAdminIds();
        if (adminIds == null || adminIds.isEmpty()) {
            // 绝不静默丢弃：用户会看到"提交失败"，而不是以为已经送达。
            throw new IllegalStateException("暂时无法提交反馈：系统里没有可接收的管理员账号");
        }

        // 同一次提交共用一个时间戳：唯一键里含 user_id，所以不同管理员之间不会互相挤掉，
        // 而"同一管理员 + 同一次提交"不可能产生第二行。
        long bizId = System.currentTimeMillis();
        String title = truncate("用户反馈 · " + type + " · 来自 " + from, TITLE_MAX);

        int created = 0;
        for (Long adminId : adminIds) {
            Notification notification = new Notification();
            notification.setUserId(adminId);
            notification.setType(NotificationType.FEEDBACK_SUBMITTED.getCode());
            notification.setBizType(NotificationType.FEEDBACK_SUBMITTED.getBizType());
            notification.setBizId(bizId);
            notification.setTitle(title);
            // 用户原文逐字入库（长度已在上面的 requireContent 里校验过）
            notification.setContent(content);
            try {
                created += notificationMapper.insertIfAbsent(notification);
            } catch (Exception e) {
                // 单个管理员失败不能让整次提交半途而废 —— 否则前面已写入的人收到、后面的收不到，
                // 而调用方只会看到一个 500。改成逐个记录、继续。
                log.error("反馈通知写入失败：adminId={}, userId={}", adminId, userId, e);
            }
        }

        log.info("受理用户反馈：userId={}, type={}, adminCount={}, created={}, bizId={}",
                userId, type, adminIds.size(), created, bizId);
        return created;
    }

    // ==================== 校验与文本工具 ====================

    /**
     * 类型：空值回落成"其他"，非空则必须在白名单内（否则 400 并把合法取值告诉调用方）。
     */
    private static String resolveType(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TYPE;
        }
        String type = raw.trim();
        if (!ALLOWED_TYPES.contains(type)) {
            throw new IllegalArgumentException("反馈类型只能是：" + String.join(" / ", ALLOWED_TYPES));
        }
        return type;
    }

    private static String requireContent(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("反馈内容不能为空");
        }
        // 先去掉首尾空白再判长度：用户粘进来的内容常带首尾换行，
        // 拿它去卡 500 会让"看起来 498 字"的内容被拒。
        String content = stripControl(raw).trim();
        if (content.isEmpty()) {
            throw new IllegalArgumentException("反馈内容不能为空");
        }
        if (content.length() > CONTENT_MAX) {
            // 明确告知当前字数与上限，不做静默截断（R2-3）。
            // 注：这里按 Java 字符（UTF-16 码元）计，一个 emoji 算 2 ——
            // 比库的字符数更严，宁可少收几个字也不让 INSERT 抛 "Data too long"。
            throw new IllegalArgumentException("反馈内容最多 " + CONTENT_MAX + " 个字，当前 "
                    + content.length() + " 个，请精简后重试");
        }
        return content;
    }

    /**
     * 用户名归一化。
     *
     * <p>昵称来自 token（是用户自己起的），会进通知标题 —— 所以
     * <b>只保留可见字符 + 去掉尖括号</b>，保证"标题里不会出现能构成标签的东西"。
     * 取不到昵称时回落成 {@code 用户#id}，绝不拼出 "null"。
     */
    private static String normalizeUsername(String username, Long userId) {
        String fallback = "用户#" + userId;
        if (username == null || username.isBlank()) {
            return fallback;
        }
        String name = stripControl(username).trim()
                .replace("<", "").replace(">", "");
        if (name.isEmpty()) {
            return fallback;
        }
        return name.length() > 30 ? name.substring(0, 30) : name;
    }

    /** 去掉控制字符（保留 \n \t）—— 换行是反馈正文的主要排版手段，不能删。 */
    private static String stripControl(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\t' || !Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max - 1) + "…";
    }
}
