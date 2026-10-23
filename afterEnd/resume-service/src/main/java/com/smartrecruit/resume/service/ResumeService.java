package com.smartrecruit.resume.service;

import com.smartrecruit.resume.dto.ParseStatusResponse;
import com.smartrecruit.resume.entity.Resume;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

public interface ResumeService {

    Long uploadResume(Long userId, MultipartFile file);

    ParseStatusResponse getParseStatus(Long resumeId);

    /**
     * 按 ID 取简历实体，供 match-service 经 Feign（GET /api/resume/{resumeId}）取简历做匹配打分。
     *
     * <p>此前 ResumeController 只有 {@code @DeleteMapping("/{resumeId}")}，
     * match-service 的 ResumeFeignClient 发的是 GET，落到同一个路径模板上
     * 会被 Spring 判为 405（"Request method 'GET' is not supported"），
     * 匹配功能因此恒报"简历不存在"。
     */
    Resume getResumeById(Long resumeId);

    List<Resume> getResumeList(Long userId);

    void deleteResume(Long resumeId);

    /**
     * 手工填写 / 修改简历基础信息（T105）。
     *
     * <p><b>为什么需要它</b>：T105 让"非简历文件"被明确拦下并提示
     * 「这看起来不是一份简历」，提示框上给的两条出路是「重新上传」和「手动填写」。
     * 改前项目里<b>没有任何"不通过文件也能建简历"的入口</b> —— 上传是唯一路径，
     * 前端 api 里那个 {@code updateResume} 在后端也没有对应端点（死接口）。
     * 不给这条路，"手动填写"就是一颗点了没反应的按钮。
     *
     * <p><b>为什么要把 parse_status 一起置 1</b>：匹配预热与推荐都只认
     * {@code parse_status = 1}（见 match-service {@code ResumeWarmupMapper}）。
     * 手工填完还留在 2（失败）的话，这份简历在智能匹配的简历选择器里依然是灰的 ——
     * 用户填了半天却用不上。就本项目语义而言，1 = "有可用的结构化数据"，
     * 手工填写同样满足，不写 1 反而是错的。
     *
     * <p>只写主表 5 个标量字段，不动教育/工作/技能子表：这些子表由解析产出，
     * 手工填写（本轮）不负责生成它们，硬造空行只会污染匹配的特征。
     */
    Resume updateBasicInfo(Long resumeId, String fullName, String phone, String email,
                           String expectedCity, String summary);

    // ==================== T79/F3' 解析加固 ====================

    /**
     * 单次解析允许的文件体积上限：<b>20MB</b>。
     *
     * <p>与上传上限（前端 50MB / nginx 60MB）<b>刻意区分开</b>：
     * 用户传得上来不代表机器必须去解析。一份真实简历是几十 KB 到几 MB，
     * 20MB 已经很宽松；超过这个量通常意味着「扫描件拼贴」或「故意喂大文件」。
     *
     * <p><b>为什么这条和上一条（扩展名白名单）必须在「解析之前」</b>：
     * {@code ResumeTextExtractor.MAX_CHARS=6000} 的截断在<b>提取之后</b> ——
     * 也就是说文件已经被完整读进内存、PDF 已被完整解码之后，才开始截断。
     * 这正是 T79 复核指出的问题：截断挡不住资源消耗，因为它发生得太晚。
     */
    long MAX_PARSE_BYTES = 20L * 1024 * 1024;

    /**
     * 解析频控窗口：10 分钟。
     *
     * <p>放在接口上而不是实现类的 private 字段里，是为了 Controller 与 Service
     * 共用同一个数字 —— 改一处就够，不会出现"提示文案说 10 分钟、实际判定是 5 分钟"
     * 这种最难查的不一致。
     */
    long PARSE_WINDOW_MS = 10 * 60 * 1000L;

    /**
     * 单个用户在 {@code PARSE_WINDOW_MS} 窗口内的解析次数上限（每用户每 10 分钟 5 次）。
     *
     * <p>放在接口上是为了让 Controller 的提示文案和 Service 的判定用同一个数字，
     * 不会哪天改了一边忘了另一边 —— 那种不一致最难查：用户看到的数字是假的。
     */
    int PARSE_MAX_IN_WINDOW = 5;

    /**
     * 目标用户当前是否还有解析配额 —— <b>只看不消耗</b>。
     *
     * <p>Controller 用它给用户即时反馈（不必等到异步任务启动才发现被拒）；
     * 真正的计数发生在 {@link #parseResumeAsync(Long, Long)} 里。
     * 两者之间理论上有一个并发窗口，但窗口只会让"极少数并发请求多通过一次"，
     * 不会让配额失控 —— 与 T78 投稿频控同款取舍。
     */
    boolean hasParseQuota(Long userId);

    /**
     * 提交一次简历解析，先过 T79/F3' 的两道闸门。
     *
     * <p><b>为什么频控必须放在这里而不是 Controller</b>：
     * 解析有<b>两个</b>入口 —— 本方法，以及 {@code uploadResume()} 上传成功后的
     * 自动解析。只守 Controller 的话，攻击者不停上传新简历就能绕过频控，
     * 每上传一次都是一次真实的 DeepSeek 计费调用。放在这里，两个入口一起守住。
     *
     * @return true=已提交异步解析；false=被闸门拦下（简历已被标记 status=2，errorMessage 写明原因）
     */
    boolean parseResumeAsync(Long resumeId, Long userId);

    /** 管理端：全部用户的简历，不按 userId 过滤。 */
    List<Resume> listAllResumes();

    /** 解析概况：总数、成功、失败、解析中。 */
    Map<String, Object> parseSummary();

    /** 最近 days 天每天的简历上传量。 */
    List<Map<String, Object>> parseStats(int days);
}