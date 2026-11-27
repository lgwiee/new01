package com.smartrecruit.match.support;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BOSS 职位链接的归一化与平台岗位 ID 抽取（T229）。
 *
 * <p><b>归一化</b>：只认 {@code https://www.zhipin.com/job_detail/<id>.html}，
 * 去掉查询串与锚点，输出规范形。它必须是全服务<b>唯一</b>的一份 ——
 * 队列去重（{@code uk_user_url}）、"命中库内岗位"的比对、投递记录与 AI 队列的 join
 * （{@code ApplicationMapper.VIEW_SELECT}）以及本单的落库判重，全都以它为键。
 * {@code ApplyQueueServiceImpl#bossPosting} 委托到这里，不再各留一份。
 *
 * <p><b>平台岗位 ID</b>：与 job-service 的 {@code SourceJobIdExtractor}（T116）同一条规则 ——
 * 路径段 {@code /job_detail/<id>.html}，{@code id} 的字符集 {@code [0-9A-Za-z_~-]}、长度 8~64。
 * 长度不满足就返回 {@code null}，判重退回链接（行为与 T116 之前一致，安全）；
 * 绝不放宽约束去"多匹配一条"—— 抽错的后果是把两个不同岗位合成一条。
 */
public final class BossPostings {

    private static final String BOSS_HOST = "www.zhipin.com";

    private static final Pattern BOSS_JOB_PATH = Pattern.compile("/job_detail/[A-Za-z0-9_~-]+[.]html");

    private static final Pattern SOURCE_JOB_ID =
            Pattern.compile("^https://" + Pattern.quote(BOSS_HOST) + "/job_detail/([0-9A-Za-z_~-]{8,64})[.]html$");

    private BossPostings() {
    }

    /**
     * 归一化。
     *
     * @return 规范形链接；不是可识别的 BOSS 职位链接时返回 {@code null}
     */
    public static String normalize(String link) {
        if (link == null || link.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(link.strip());
            String path = uri.getRawPath();
            if ("https".equals(uri.getScheme()) && BOSS_HOST.equals(uri.getRawAuthority())
                    && path != null && BOSS_JOB_PATH.matcher(path).matches()) {
                return "https://" + BOSS_HOST + path;
            }
        } catch (IllegalArgumentException ignored) {
            // 链接格式无法校验时保持未关联。
        }
        return null;
    }

    /**
     * 从<b>规范形</b>链接里抽平台岗位 ID。
     *
     * @return 平台岗位 ID；形态不符合 T116 约束（长度不在 8~64）时返回 {@code null}
     */
    public static String sourceJobId(String posting) {
        if (posting == null) {
            return null;
        }
        Matcher matcher = SOURCE_JOB_ID.matcher(posting);
        return matcher.matches() ? matcher.group(1) : null;
    }
}
