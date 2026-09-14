package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.enums.StoryOrigin;
import com.smartrecruit.common.enums.StoryQuestionType;
import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.dto.ResumeFact;
import com.smartrecruit.match.dto.StoryCreateRequest;
import com.smartrecruit.match.dto.StoryDraftItem;
import com.smartrecruit.match.dto.StoryDraftRequest;
import com.smartrecruit.match.dto.StoryDraftResponse;
import com.smartrecruit.match.entity.InterviewStory;
import com.smartrecruit.match.feign.UserAiFeignClient;
import com.smartrecruit.match.feign.dto.AiChatRequestDTO;
import com.smartrecruit.match.feign.dto.AiChatResponseDTO;
import com.smartrecruit.match.mapper.InterviewStoryMapper;
import com.smartrecruit.match.service.InterviewStoryService;
import com.smartrecruit.match.service.ai.StoryDraftAssistant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 经历素材库实现（T16/P3）。
 *
 * <p>两个关键实现点：
 *
 * <ol>
 *   <li><b>草稿不入库。</b>{@link #draft} 全程只读，一次 {@code INSERT} 都没有。
 *       想入库只有 {@link #create}，而那要求 {@code confirmed=true}。
 *       这不是流程约定，是代码里没有别的写库路径。</li>
 *   <li><b>AI 不可用不许失败。</b>没配 Key、免费额度用完、user-service 超时 ——
 *       一律降级成 {@code aiAvailable=false} + 原因，HTTP 200。
 *       素材库的主体功能是"手写和管理"，AI 只是加速器；
 *       AI 挂了不能让整页白屏（与 P2 的 explain 同一原则）。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewStoryServiceImpl implements InterviewStoryService {

    /** AI 通道：本次没有走 AI。取值与 match-service 既有的 explain 口径保持一致。 */
    private static final String CHANNEL_NONE = "none";

    private final InterviewStoryMapper interviewStoryMapper;

    private final UserAiFeignClient userAiFeignClient;

    private final StoryDraftAssistant storyDraftAssistant;

    @Override
    public List<InterviewStory> list(Long userId, String questionType) {
        List<InterviewStory> stories;
        if (questionType == null || questionType.isBlank()) {
            stories = interviewStoryMapper.selectByUserId(userId);
        } else {
            StoryQuestionType type = StoryQuestionType.of(questionType);
            if (type == null) {
                throw new IllegalArgumentException("问题类型不合法：" + questionType
                        + "；合法取值：" + String.join(", ", StoryQuestionType.codes()));
            }
            stories = interviewStoryMapper.selectByUserAndType(userId, type.getCode());
        }
        if (stories == null) {
            return new ArrayList<>();
        }
        stories.forEach(this::decorate);
        return stories;
    }

    @Override
    public InterviewStory get(Long userId, Long storyId) {
        InterviewStory story = interviewStoryMapper.selectById(storyId);
        if (story == null) {
            throw new IllegalArgumentException("经历素材不存在：id=" + storyId);
        }
        if (!userId.equals(story.getUserId())) {
            throw new IllegalArgumentException("无权查看他人的经历素材");
        }
        return decorate(story);
    }

    @Override
    public InterviewStory create(Long userId, StoryCreateRequest request) {
        requireConfirmed(request);
        StoryQuestionType type = resolveType(request.getQuestionType());
        String title = requireText(request.getTitle(), "title（素材标题）");
        String action = requireText(request.getAction(), "action（具体做了什么）");

        InterviewStory story = new InterviewStory();
        story.setUserId(userId);
        story.setTitle(title);
        story.setQuestionType(type.getCode());
        story.setSituation(trimToNull(request.getSituation()));
        story.setTask(trimToNull(request.getTask()));
        story.setAction(action);
        story.setResult(trimToNull(request.getResult()));
        story.setReflection(trimToNull(request.getReflection()));
        story.setTags(trimToNull(request.getTags()));

        StoryOrigin origin = StoryOrigin.of(request.getOrigin());
        story.setOrigin((origin == null ? StoryOrigin.defaultOrigin() : origin).getCode());
        story.setSourceResumeId(request.getSourceResumeId());
        story.setConfirmedAt(LocalDateTime.now());

        interviewStoryMapper.insert(story);
        log.info("经历素材入库：userId={} storyId={} type={} origin={}",
                userId, story.getId(), type.getCode(), story.getOrigin());
        // 回读一次再返回：created_at / updated_at / confirmed_at 都是数据库默认值，
        // 刚 insert 的对象里这几个字段还是 null。回读一次让接口的返回和列表页一致，
        // 前端不用为"新建的那一条字段比别人少"写特例。
        return decorate(interviewStoryMapper.selectById(story.getId()));
    }

    @Override
    public InterviewStory update(Long userId, Long storyId, StoryCreateRequest request) {
        InterviewStory story = interviewStoryMapper.selectById(storyId);
        if (story == null) {
            throw new IllegalArgumentException("经历素材不存在：id=" + storyId);
        }
        if (!userId.equals(story.getUserId())) {
            throw new IllegalArgumentException("无权修改他人的经历素材");
        }
        requireConfirmed(request);

        if (request.getTitle() != null) {
            story.setTitle(requireText(request.getTitle(), "title（素材标题）"));
        }
        if (request.getQuestionType() != null && !request.getQuestionType().isBlank()) {
            story.setQuestionType(resolveType(request.getQuestionType()).getCode());
        }
        if (request.getAction() != null) {
            story.setAction(requireText(request.getAction(), "action（具体做了什么）"));
        }
        story.setSituation(trimToNull(request.getSituation()));
        story.setTask(trimToNull(request.getTask()));
        story.setResult(trimToNull(request.getResult()));
        story.setReflection(trimToNull(request.getReflection()));
        story.setTags(trimToNull(request.getTags()));

        interviewStoryMapper.updateById(story);
        return decorate(interviewStoryMapper.selectById(storyId));
    }

    @Override
    public void delete(Long userId, Long storyId) {
        InterviewStory story = interviewStoryMapper.selectById(storyId);
        if (story == null) {
            throw new IllegalArgumentException("经历素材不存在：id=" + storyId);
        }
        if (!userId.equals(story.getUserId())) {
            throw new IllegalArgumentException("无权删除他人的经历素材");
        }
        interviewStoryMapper.deleteById(storyId);
        log.info("经历素材删除：userId={} storyId={}", userId, storyId);
    }

    @Override
    public StoryDraftResponse draft(Long userId, String authorization, StoryDraftRequest request) {
        long start = System.currentTimeMillis();
        StoryDraftResponse response = new StoryDraftResponse();

        // ---- 1. 取材对象：请求指定的简历，或该用户最新一份 ----
        Long resumeId = request == null ? null : request.getResumeId();
        if (resumeId == null) {
            resumeId = interviewStoryMapper.selectLatestResumeId(userId);
        } else if (interviewStoryMapper.countResumeOwnedBy(resumeId, userId) == 0) {
            // 越权取材：拿别人的 resumeId 来生成"我的经历"是绝对不能通过的。
            throw new IllegalArgumentException("简历不存在或不属于当前用户：resumeId=" + resumeId);
        }
        response.setSourceResumeId(resumeId);

        if (resumeId == null) {
            response.setAiAvailable(false);
            response.setSource(CHANNEL_NONE);
            response.setReason("还没有上传简历，无法生成草稿；可以先手写一条素材，或先去上传简历。");
            response.setElapsedMs(System.currentTimeMillis() - start);
            return response;
        }

        // ---- 2. 取材：只取简历里已有的真实经历 ----
        List<ResumeFact> facts = new ArrayList<>();
        List<ResumeFact> works = interviewStoryMapper.selectWorkFacts(resumeId);
        if (works != null) {
            facts.addAll(works);
        }
        List<ResumeFact> educations = interviewStoryMapper.selectEducationFacts(resumeId);
        if (educations != null) {
            facts.addAll(educations);
        }
        response.setFactCount(facts.size());

        if (facts.isEmpty()) {
            // 没有任何素材可拆时**不调 AI**：既省额度，也避免模型在空输入上自由发挥
            // ——那正是"编造经历"最容易发生的地方。
            response.setAiAvailable(false);
            response.setSource(CHANNEL_NONE);
            response.setReason("简历里没有工作/教育经历可拆解，请先在简历里补上项目或实习经历，或直接手写素材。");
            response.setElapsedMs(System.currentTimeMillis() - start);
            return response;
        }

        StoryQuestionType focus = null;
        if (request.getQuestionType() != null && !request.getQuestionType().isBlank()) {
            focus = StoryQuestionType.of(request.getQuestionType());
            if (focus == null) {
                throw new IllegalArgumentException("问题类型不合法：" + request.getQuestionType()
                        + "；合法取值：" + String.join(", ", StoryQuestionType.codes()));
            }
        }

        // ---- 3. 调 AI（复用 P2 的每用户 Key + 免费额度链路） ----
        AiChatRequestDTO chatRequest = new AiChatRequestDTO();
        chatRequest.setSystemPrompt(storyDraftAssistant.systemPrompt());
        chatRequest.setUserPrompt(storyDraftAssistant.userPrompt(
                interviewStoryMapper.selectResumeSummary(resumeId), facts, focus));
        chatRequest.setMaxTokens(StoryDraftAssistant.DRAFT_MAX_TOKENS);

        try {
            Result<AiChatResponseDTO> feignResult = userAiFeignClient.chat(authorization, chatRequest);
            AiChatResponseDTO data = feignResult == null ? null : feignResult.getData();
            if (data == null) {
                response.setAiAvailable(false);
                response.setSource(CHANNEL_NONE);
                response.setReason(feignResult == null
                        ? "AI 服务没有返回内容，可以先手写素材。"
                        : "AI 服务返回异常：" + feignResult.getMessage());
            } else {
                response.setUsedFreeTrial(data.isUsedFreeTrial());
                response.setSource(data.getSource() == null ? CHANNEL_NONE : data.getSource());
                response.setReason(data.getReason());
                response.setModel(data.getModel());
                response.setHttpStatus(data.getHttpStatus());
                if (data.isOk()) {
                    List<StoryDraftItem> drafts = storyDraftAssistant.parse(data.getContent(), resumeId);
                    response.setDrafts(drafts);
                    if (drafts.isEmpty()) {
                        // AI 通了但没有可解析的草稿：这同样算"没拿到草稿"。
                        response.setReason("AI 没有返回可用的素材草稿，可以稍后重试或直接手写。");
                    }
                }
                // aiAvailable 的语义是「本次真的拿到了可用草稿」，判据就是 drafts 非空。
                // 不能直接透传 user-service 的 aiAvailable —— 那个字段回答的是
                // 「这个用户有没有可用的 Key」，实测里出现过「aiAvailable=true 但上游 401、
                // 一条草稿也没有」的组合，前端照着渲染只会得到一个空面板。
                // 通道信息（own_key / free_trial / none、httpStatus、reason）在别的字段里已经给全。
                response.setAiAvailable(!response.getDrafts().isEmpty());
            }
        } catch (Exception e) {
            // 跨服务调用失败绝不能变成 500：草稿只是加速器，手写通道必须始终可用。
            log.warn("调用 user-service 的 AI 转发接口失败，本次不返回草稿：userId={}, resumeId={}",
                    userId, resumeId, e);
            response.setAiAvailable(false);
            response.setSource(CHANNEL_NONE);
            response.setReason("AI 服务暂时不可用（" + e.getClass().getSimpleName()
                    + "），可以先手写素材，稍后再试自动草稿。");
        }

        response.setElapsedMs(System.currentTimeMillis() - start);
        return response;
    }

    // ============================ 内部工具 ============================

    private InterviewStory decorate(InterviewStory story) {
        if (story == null) {
            return null;
        }
        StoryQuestionType type = StoryQuestionType.of(story.getQuestionType());
        story.setQuestionTypeLabel(type == null ? story.getQuestionType() : type.getLabel());
        return story;
    }

    /**
     * 确认闸门。{@code confirmed} 必须显式为 true。
     *
     * <p>为什么不用"字段缺省即视为确认"：那样前端少拼一个字段就会静默入库，
     * 而这里恰恰是要"没确认就进不来"。宁可多写一行 {@code confirmed=true}。
     */
    private static void requireConfirmed(StoryCreateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (!Boolean.TRUE.equals(request.getConfirmed())) {
            throw new IllegalArgumentException(
                    "必须经用户确认后才能入库：请求需带 confirmed=true。"
                            + "AI 生成的草稿请先用 POST /api/story/draft 取回、由用户修改后再提交。");
        }
    }

    private static StoryQuestionType resolveType(String raw) {
        StoryQuestionType type = StoryQuestionType.of(raw);
        if (type == null) {
            throw new IllegalArgumentException("问题类型不合法：" + raw
                    + "；合法取值：" + String.join(", ", StoryQuestionType.codes()));
        }
        return type;
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
