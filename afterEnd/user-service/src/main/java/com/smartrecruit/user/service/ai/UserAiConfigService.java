package com.smartrecruit.user.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.user.dto.*;
import com.smartrecruit.user.entity.UserAiConfig;
import com.smartrecruit.user.entity.UserAiProvider;
import com.smartrecruit.user.mapper.UserAiConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 每用户自带 DeepSeek API Key + 一次免费额度（T16/P2 的核心业务类）。
 *
 * <h3>三条调用分支（需求书 5.3）</h3>
 * <ol>
 *   <li><b>有自己的 Key</b> → 用他的 Key/baseUrl/model 调，不消耗平台免费额度；</li>
 *   <li><b>没有自己的 Key 且 free_used=0</b> → 用平台内置 Key 调，成功后 free_used 置 1，
 *       响应带 {@code usedFreeTrial=true}，前端提示"这是你的一次免费体验"；</li>
 *   <li><b>没有自己的 Key 且 free_used=1</b> → <b>不调 AI</b>，返回
 *       {@code aiAvailable=false} + 原因；规则匹配结果照常返回（优雅降级）。</li>
 * </ol>
 *
 * <h3>免费额度的领取顺序：先占坑、再调用、失败就退回</h3>
 * 如果在"调用成功之后"才把 free_used 置 1，两个并发请求可能同时读到 0 而各用一次；
 * 反过来若"调用失败也照扣"，用户网络抖一下免费机会就没了。
 * 所以这里先用 {@code WHERE free_used = 0} 原子占坑，上游失败时再退回 0。
 *
 * <h3>安全红线</h3>
 * <ul>
 *   <li>平台内置 Key 只从配置/环境变量读（{@code DEEPSEEK_API_KEY}），<b>代码里没有默认值</b>；</li>
 *   <li>用户 Key 落库前必须过 {@link KeyCipherService#encrypt}，对外只给
 *       {@link KeyCipherService#mask} 的产物；</li>
 *   <li>本类所有日志都经过 {@code mask()}，<b>没有任何一行会把 Key 原样打出来</b>。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserAiConfigService {

    private static final String DEFAULT_PROVIDER = "deepseek";
    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-chat";

    /** 连接测试不需要等太久：超过这个秒数直接判失败，免得前端按钮转圈转到天荒地老。 */
    private static final int TEST_TIMEOUT_SECONDS = 20;

    /**
     * {@code daily_quota} 里"不限次数"的取值：<b>0（以及 null、负数）＝ 不限</b>。
     *
     * <p><b>为什么必须是 0 = 不限，而不是 0 = 一次都不许用</b>：
     * 库里现存行的 {@code daily_quota} 全是 0（建行时写死的默认值）。若把 0 解释成
     * "配额为 0"，本次改动一上线就会把所有已有账号一次性挡在门外 —— 那是<b>行为回退</b>，
     * 不是加固。所以取 0 = 不限，与改造前的行为<b>逐字节一致</b>，
     * 只有显式配了正数的账号才会被限额。
     *
     * <p>这个语义同时写在 {@code AiConfigResponse#dailyQuota} /
     * {@code AiQuotaResponse#dailyQuota} 的注释里，与个人中心界面的文案同源。
     */
    public static final int QUOTA_UNLIMITED = 0;

    private final UserAiConfigMapper userAiConfigMapper;
    private final KeyCipherService keyCipherService;
    private final AiChatClient aiChatClient;

    /**
     * T98：多 Provider 通道的存储。Key 不再从 {@code user_ai_config.api_key_cipher} 读，
     * 一律走这张表 —— 否则"用户看到自己配了三家、实际只用其中一份"这种幻觉迟早出现。
     */
    private final UserAiProviderService userAiProviderService;

    /**
     * 平台内置 Key。**只从环境变量读**：
     * 优先 {@code app.ai.deepseek.api-key}（application.yaml 里写的是 {@code ${DEEPSEEK_API_KEY:}}），
     * 兜底直接读环境变量 {@code DEEPSEEK_API_KEY}。
     * 默认值故意留空——没配就是"不支持免费体验"，而不是"偷偷用一个写死的 Key"。
     */
    @Value("${app.ai.deepseek.api-key:${DEEPSEEK_API_KEY:}}")
    private String platformApiKey;

    @Value("${app.ai.deepseek.base-url:https://api.deepseek.com}")
    private String platformBaseUrl;

    @Value("${app.ai.deepseek.model:deepseek-chat}")
    private String platformModel;

    @Value("${app.ai.deepseek.timeout-seconds:60}")
    private int timeoutSeconds;

    @Value("${app.ai.deepseek.max-tokens:700}")
    private int defaultMaxTokens;

    // ======================================================================
    // 对外四件事：读配置 / 存配置 / 测连接 / 查额度
    // ======================================================================

    public AiConfigResponse getConfig(Long userId) {
        UserAiConfig row = find(userId);
        AiConfigResponse resp = new AiConfigResponse();

        // ① 额度状态：与"用哪家服务商"无关，所以仍然留在 user_ai_config 里（T98 没动它）。
        if (row == null) {
            resp.setFreeUsed(false);
            resp.setUsedToday(0);
            resp.setDailyQuota(0);
        } else {
            resp.setFreeUsed(isFreeUsed(row));
            // K3：显示值也要按跨日口径折算，否则会把"昨天用了几次"当成"今天已用几次"。
            resp.setUsedToday(effectiveUsedToday(row.getUsedToday(), row.getLastUsedDate(), LocalDate.now()));
            resp.setDailyQuota(nvl(row.getDailyQuota()));
            resp.setLastUsedDate(row.getLastUsedDate());
        }
        resp.setPlatformKeyConfigured(isPlatformKeyConfigured());

        // ② 三个通道：没配过的那家也返回（hasKey=false + 预设值），前端三张卡结构稳定。
        List<AiProviderView> providers = userAiProviderService.views(userId);
        resp.setProviders(providers);

        // ③ 兼容旧字段（工单任务 2 的硬要求：旧前端不改也不报错）。
        //    把 provider/baseUrl/model/apiKeyMasked 投影成"默认通道"的值，
        //    这样旧版页面读扁平结构读到的就是当前真正在用的那家。
        AiProviderView defaultView = null;
        for (AiProviderView view : providers) {
            if (view.isDefault()) {
                defaultView = view;
                break;
            }
        }
        if (defaultView == null && !providers.isEmpty()) {
            defaultView = providers.get(0);
        }
        if (defaultView != null) {
            resp.setProvider(defaultView.getProvider());
            resp.setBaseUrl(defaultView.getBaseUrl());
            resp.setModel(defaultView.getModel());
            resp.setHasOwnKey(defaultView.isHasKey());
            resp.setApiKeyMasked(defaultView.getApiKeyMasked());
        }

        // ④ 当前通道
        AiCredential credential = resolveCredential(userId);
        resp.setCanUseAI(credential.usable());
        resp.setReason(credential.usable() ? null : credential.reason());
        // T100：activeProvider **永远给一个确定的 provider 名**（默认通道 → 兜底 deepseek 预设）。
        // 改前这里取 credential.provider()，而默认通道没配 Key 时凭证解析结果是 NONE、
        // provider 为 null，前端就拿到空串 —— 界面上只能显示"当前通道：（空）"。
        // "空串到底是没配 Key 还是没设默认"，这是接口该回答的问题，不该丢给前端猜。
        resp.setActiveProvider(activeProviderName(defaultView));
        resp.setActiveProviderReady(defaultView != null && defaultView.isHasKey());
        resp.setActiveChannel(credential.channel().getCode());
        return resp;
    }

    /**
     * {@code activeProvider} 的统一取值（T100）：默认通道优先，否则 deepseek 预设。
     *
     * <p>抽出来是因为 {@link #getConfig} 与 {@link #getQuota} 必须说同一句话 ——
     * 两个接口给不同的 activeProvider，前端两处显示就会打架。
     */
    private static String activeProviderName(AiProviderView defaultView) {
        if (defaultView != null && hasText(defaultView.getProvider())) {
            return defaultView.getProvider();
        }
        return AiProviderPreset.DEEPSEEK.getCode();
    }

    /**
     * 保存配置（旧接口，等价于"保存默认通道"）。
     *
     * <p>apiKey 的三态见 {@link AiConfigUpdateRequest}（T100 修正）：
     * <b>缺字段/null/空串 = 保持不变</b>，只有 {@code __CLEAR__} 才清除，其它 = 覆盖。
     *
     * <p>改前 null 也是清除，而 JSON 缺字段就是 null —— 只发 {@code {"model":"..."}}
     * 会把用户默认通道的 Key 一起清掉（实测事故）。T100 起破坏性操作必须显式表达。
     *
     * <p>用 {@code LambdaUpdateWrapper} 显式 set 每一列，是因为 MyBatis-Plus 的
     * {@code updateById} 默认忽略 null 字段——用它"清除 Key"会变成静默无操作。
     */
    public AiConfigResponse saveConfig(Long userId, AiConfigUpdateRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        ensureRowExists(userId);

        // 目标是哪一家：请求体指定 > 当前默认 > deepseek 预设。
        // 旧接口的语义是"保存我当前的配置"，所以目标天然就是默认通道。
        String targetProvider = hasText(req.getProvider())
                ? AiProviderPreset.of(req.getProvider()).getCode()
                : blankToDefault(userAiProviderService.defaultProviderCode(userId),
                        AiProviderPreset.DEEPSEEK.getCode());

        // baseUrl/model 留空 = 沿用已保存值/预设（与旧实现"没传就不改"一致）；
        // apiKey 三态由 providerService 统一处理（null/空串=不改，只有 __CLEAR__=清除）。
        userAiProviderService.save(userId, targetProvider, req.getBaseUrl(), req.getModel(),
                req.getApiKey(), true);

        // user_ai_config 的三列跟随默认通道同步写：旧版本代码、历史 SQL 查询、
        // 以及"删表回滚"之后的旧逻辑，读到的都还是当前真正生效的值。
        syncLegacyProviderColumns(userId, targetProvider);
        return getConfig(userId);
    }

    /**
     * 连通性测试。
     *
     * <p>优先级：请求体里带的 Key → 库里已保存的 Key → 平台内置 Key。
     * <b>本接口不消耗免费额度、也不改 used_today</b>：
     * 它是一次"探针"，扣额度会让用户不敢测，而测试恰恰是填错 Key 时最该鼓励的操作。
     */
    public AiConfigTestResponse testConnection(Long userId, AiConfigTestRequest req) {
        AiConfigTestResponse resp = new AiConfigTestResponse();
        long start = System.currentTimeMillis();

        String apiKey;
        String baseUrl;
        String model;
        boolean ownKey;

        // T98：Key 从默认通道的 provider 行读（旧版是从 user_ai_config.api_key_cipher 读）。
        UserAiProvider def = userAiProviderService.findDefault(userId);
        String storedBaseUrl = (def != null && hasText(def.getBaseUrl())) ? def.getBaseUrl() : DEFAULT_BASE_URL;
        String storedModel = (def != null && hasText(def.getModel())) ? def.getModel() : DEFAULT_MODEL;

        if (req != null && hasText(req.getApiKey())) {
            apiKey = req.getApiKey().trim();
            baseUrl = blankToDefault(req.getBaseUrl(), storedBaseUrl);
            model = blankToDefault(req.getModel(), storedModel);
            ownKey = true;
        } else if (def != null && hasText(def.getApiKeyCipher())) {
            try {
                apiKey = keyCipherService.decrypt(def.getApiKeyCipher());
            } catch (Exception e) {
                resp.setOk(false);
                resp.setHttpStatus(0);
                resp.setMessage("已保存的 API Key 无法解密（服务端加密密钥可能变更过），请重新填写");
                resp.setLatencyMs(System.currentTimeMillis() - start);
                return resp;
            }
            baseUrl = blankToDefault(req == null ? null : req.getBaseUrl(), storedBaseUrl);
            model = blankToDefault(req == null ? null : req.getModel(), storedModel);
            ownKey = true;
        } else if (isPlatformKeyConfigured()) {
            apiKey = platformApiKey;
            baseUrl = platformBaseUrl;
            model = platformModel;
            ownKey = false;
        } else {
            resp.setOk(false);
            resp.setHttpStatus(0);
            resp.setMessage("尚未填写 API Key，且服务端未配置内置 Key（DEEPSEEK_API_KEY），无法测试");
            resp.setLatencyMs(System.currentTimeMillis() - start);
            return resp;
        }

        AiCallResult result = aiChatClient.ping(baseUrl, apiKey, model, TEST_TIMEOUT_SECONDS);
        resp.setOk(result.ok());
        resp.setHttpStatus(result.httpStatus());
        resp.setUsedOwnKey(ownKey);
        resp.setModel(model);
        resp.setMessage(result.ok() ? ("连接成功，Key 有效（模型 " + model + "）") : result.message());
        resp.setLatencyMs(System.currentTimeMillis() - start);
        return resp;
    }

    /**
     * 指定 provider 的连通性测试（T98，{@code POST /provider/test}）。
     *
     * <p>与旧 {@link #testConnection} 的区别只有一处：<b>由前端指名测哪一家</b>，
     * 而不是"当前默认那一家"。三张卡片各有自己的测试按钮，用户需要在保存前
     * 先确认某一把 Key 能不能通 —— 测试别的通道不该改动默认设置。
     *
     * <p><b>仍然不消耗免费额度、不改 used_today</b>：探针就是探针。
     */
    public AiConfigTestResponse testProvider(Long userId, AiProviderTestRequest req) {
        AiConfigTestResponse resp = new AiConfigTestResponse();
        long start = System.currentTimeMillis();

        if (req == null || !hasText(req.getProvider())) {
            resp.setOk(false);
            resp.setHttpStatus(0);
            resp.setMessage("provider 不能为空，可选值：deepseek / zhipu / openai");
            resp.setLatencyMs(System.currentTimeMillis() - start);
            return resp;
        }

        AiProviderPreset preset;
        try {
            preset = AiProviderPreset.of(req.getProvider());
        } catch (IllegalArgumentException e) {
            resp.setOk(false);
            resp.setHttpStatus(0);
            resp.setMessage(e.getMessage());
            resp.setLatencyMs(System.currentTimeMillis() - start);
            return resp;
        }

        // 用户正在编辑的 baseUrl 先过一遍格式校验：填了 http 就直接说清楚，
        // 而不是发出去拿一个含糊的"无法连接"。
        String requestBaseUrl = hasText(req.getBaseUrl())
                ? UserAiProviderService.validateBaseUrl(req.getBaseUrl()) : null;
        String requestModel = hasText(req.getModel())
                ? UserAiProviderService.validateModel(req.getModel()) : null;

        UserAiProvider row = userAiProviderService.find(userId, preset.getCode());
        String storedBaseUrl = (row != null && hasText(row.getBaseUrl()))
                ? row.getBaseUrl() : preset.getPresetBaseUrl();
        String storedModel = (row != null && hasText(row.getModel()))
                ? row.getModel() : preset.getPresetModel();

        String apiKey;
        String baseUrl = blankToDefault(requestBaseUrl, storedBaseUrl);
        String model = blankToDefault(requestModel, storedModel);
        boolean ownKey;

        if (hasText(req.getApiKey())) {
            apiKey = req.getApiKey().trim();
            ownKey = true;
        } else if (row != null && hasText(row.getApiKeyCipher())) {
            try {
                apiKey = keyCipherService.decrypt(row.getApiKeyCipher());
            } catch (Exception e) {
                resp.setOk(false);
                resp.setHttpStatus(0);
                resp.setMessage("该通道已保存的 API Key 无法解密（服务端加密密钥可能变更过），请重新填写");
                resp.setLatencyMs(System.currentTimeMillis() - start);
                return resp;
            }
            ownKey = true;
        } else if (preset == AiProviderPreset.DEEPSEEK && isPlatformKeyConfigured()) {
            // 平台内置 Key 只有 DeepSeek 一家，别的通道不能借它来"测通"。
            apiKey = platformApiKey;
            baseUrl = platformBaseUrl;
            model = platformModel;
            ownKey = false;
        } else {
            resp.setOk(false);
            resp.setHttpStatus(0);
            resp.setMessage("该通道尚未配置 API Key，请先填写后再测试");
            resp.setLatencyMs(System.currentTimeMillis() - start);
            return resp;
        }

        AiCallResult result = aiChatClient.ping(baseUrl, apiKey, model, TEST_TIMEOUT_SECONDS);
        resp.setOk(result.ok());
        resp.setHttpStatus(result.httpStatus());
        resp.setUsedOwnKey(ownKey);
        resp.setModel(model);
        resp.setMessage(result.ok()
                ? ("连接成功，Key 有效（" + preset.getLabel() + " · " + model + "）")
                : result.message());
        resp.setLatencyMs(System.currentTimeMillis() - start);

        // 只打 provider 与状态码：失败原因里可能有上游校验信息，但不含 Key 本身。
        log.info("用户 {} 测试 {} 通道：ok={}，HTTP {}，用时 {}ms",
                userId, preset.getCode(), result.ok(), result.httpStatus(), resp.getLatencyMs());
        return resp;
    }

    public AiQuotaResponse getQuota(Long userId) {
        UserAiConfig row = find(userId);
        AiQuotaResponse resp = new AiQuotaResponse();

        // T98：hasOwnKey / apiKeyMasked 指的是"默认通道有没有 Key"，
        // 而不是"user_ai_config 那一列有没有密文"——后者已经不再被读了。
        AiProviderView defaultProvider = null;
        for (AiProviderView view : userAiProviderService.views(userId)) {
            if (view.isDefault()) {
                defaultProvider = view;
                break;
            }
        }
        boolean hasOwnKey = defaultProvider != null && defaultProvider.isHasKey();
        boolean freeUsed = isFreeUsed(row);

        resp.setHasOwnKey(hasOwnKey);
        resp.setApiKeyMasked(defaultProvider == null ? null : defaultProvider.getApiKeyMasked());
        resp.setFreeUsed(freeUsed);
        resp.setFreeRemaining(freeUsed ? 0 : 1);
        resp.setPlatformKeyConfigured(isPlatformKeyConfigured());
        resp.setUsedToday(effectiveUsedToday(
                row == null ? null : row.getUsedToday(),
                row == null ? null : row.getLastUsedDate(),
                LocalDate.now()));
        resp.setDailyQuota(nvl(row == null ? null : row.getDailyQuota()));

        AiCredential credential = resolveCredential(userId);
        resp.setCanUseAI(credential.usable());
        resp.setChannel(credential.channel().getCode());
        // T100：与 getConfig 同一口径 —— 即使默认通道没 Key 也给出 provider 名，
        // 并用 activeProviderReady 单独表达"这一家配好了没有"。
        resp.setActiveProvider(activeProviderName(defaultProvider));
        resp.setActiveProviderReady(hasOwnKey);
        if (credential.usable()) {
            resp.setReason(credential.channel() == AiChannel.OWN_KEY
                    ? "正在使用你自己的 API Key"
                    : "还可以使用一次平台提供的免费 AI 体验");
        } else {
            resp.setReason(credential.reason());
        }
        return resp;
    }

    // ======================================================================
    // T98：多 Provider 的写操作（校验 + 交给 UserAiProviderService + 同步旧列）
    // ======================================================================

    /**
     * 保存指定通道。<b>不切换默认</b>（切换是 {@link #setDefaultProvider}）。
     *
     * <p>例外：该用户此前没有任何通道时，第一条会自动成为默认 —— 这是
     * {@code UserAiProviderService#save} 里的 {@code firstChannel} 规则，
     * 否则会出现"配好了 Key 但没有任何默认通道、AI 仍然不可用"的僵尸状态。
     */
    public void saveProvider(Long userId, AiProviderSaveRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        AiProviderPreset preset = AiProviderPreset.of(req.getProvider());
        ensureRowExists(userId);
        userAiProviderService.save(userId, preset.getCode(), req.getBaseUrl(), req.getModel(),
                req.getApiKey(), false);

        if (preset.getCode().equals(userAiProviderService.defaultProviderCode(userId))) {
            syncLegacyProviderColumns(userId, preset.getCode());
        }
    }

    /** 清除某通道的 Key（保留行与默认标记）。 */
    public void clearProviderKey(Long userId, String providerCode) {
        userAiProviderService.clearKey(userId, providerCode);
    }

    /** 切换默认通道，并把默认值同步回 {@code user_ai_config} 的三列。 */
    public void setDefaultProvider(Long userId, String providerCode) {
        AiProviderPreset preset = AiProviderPreset.of(providerCode);
        ensureRowExists(userId);
        userAiProviderService.setDefault(userId, preset.getCode());
        syncLegacyProviderColumns(userId, preset.getCode());
    }

    // ======================================================================
    // 内部：给 match-service 的 AI 转发
    // ======================================================================

    /**
     * 代 match-service 调一次 AI。Key 全程留在本服务内。
     *
     * <p>返回值永远不会抛异常：没通道 → {@code aiAvailable=false}；
     * 上游失败 → {@code aiAvailable=true, ok=false} 并把上游错误如实带回去。
     */
    public AiChatResponse chat(Long userId, AiChatRequest req) {
        AiChatResponse resp = new AiChatResponse();
        resp.setModel(platformModel);

        if (req == null || !hasText(req.getUserPrompt())) {
            resp.setOk(false);
            resp.setAiAvailable(false);
            resp.setSource(AiChannel.NONE.getCode());
            resp.setReason("提示词为空，未发起 AI 调用");
            return resp;
        }

        AiCredential credential = resolveCredential(userId);
        resp.setSource(credential.channel().getCode());

        if (!credential.usable()) {
            resp.setOk(false);
            resp.setAiAvailable(false);
            resp.setReason(credential.reason());
            return resp;
        }

        resp.setModel(credential.model());

        boolean freeTrial = credential.channel() == AiChannel.FREE_TRIAL;
        // 先占坑：并发下只有一个请求能把 free_used 从 0 改成 1。
        if (freeTrial && !claimFreeTrial(userId)) {
            resp.setOk(false);
            resp.setAiAvailable(false);
            resp.setReason("免费额度已用完，请在个人中心为某个 AI 通道填写自己的 API Key");
            return resp;
        }

        int maxTokens = (req.getMaxTokens() == null || req.getMaxTokens() <= 0)
                ? defaultMaxTokens
                : req.getMaxTokens();

        AiCallResult result = aiChatClient.chat(
                credential.baseUrl(), credential.apiKey(), credential.model(),
                req.getSystemPrompt(), req.getUserPrompt(), maxTokens, timeoutSeconds);

        resp.setHttpStatus(result.httpStatus());

        if (!result.ok()) {
            if (freeTrial) {
                // 上游失败不该扣掉用户唯一的一次免费机会。
                releaseFreeTrial(userId);
            }
            resp.setOk(false);
            resp.setAiAvailable(true);
            resp.setReason(result.message());
            log.warn("用户 {} 的 AI 调用失败（通道 {}，HTTP {}），未产生可用文案",
                    userId, credential.channel().getCode(), result.httpStatus());
            return resp;
        }

        recordUsage(userId, freeTrial);
        resp.setOk(true);
        resp.setAiAvailable(true);
        resp.setContent(result.content());
        resp.setUsedFreeTrial(freeTrial);
        resp.setReason(freeTrial ? "本次使用了平台提供的一次免费 AI 体验" : null);
        return resp;
    }

    // ======================================================================
    // 内部实现
    // ======================================================================

    /**
     * 决定这一次该用哪把钥匙。三条分支的判断顺序即需求书 5.3 的顺序。
     *
     * <p><b>K3：额度判定排在最前面</b>。配额耗尽的账号，无论走自己的 Key 还是平台免费额度，
     * 都不该再发出调用 —— 否则"每日额度"就只是一个展示用的数字（这正是 K3 要修的东西）。
     */
    private AiCredential resolveCredential(Long userId) {
        UserAiConfig row = find(userId);
        String decryptIssue = null;

        String quotaIssue = quotaRejection(
                row == null ? null : row.getDailyQuota(),
                row == null ? null : row.getUsedToday(),
                row == null ? null : row.getLastUsedDate(),
                LocalDate.now());
        if (quotaIssue != null) {
            return AiCredential.none(quotaIssue);
        }

        // ① 用户的 Key：只看**默认通道**那一条。
        //    刻意不在"默认通道没 Key 时自动借用别家的 Key"：
        //    用户在界面上把默认切到智谱，AI 却偷偷用 DeepSeek 的 Key，
        //    账（调的是谁家）和界面（显示的是谁家）就对不上了 —— 宁可如实说"未配置"。
        UserAiProvider def = userAiProviderService.findDefault(userId);
        if (def != null && hasText(def.getApiKeyCipher())) {
            try {
                String plain = keyCipherService.decrypt(def.getApiKeyCipher());
                if (hasText(plain)) {
                    return new AiCredential(
                            AiChannel.OWN_KEY,
                            def.getProvider(),
                            plain,
                            blankToDefault(def.getBaseUrl(), DEFAULT_BASE_URL),
                            blankToDefault(def.getModel(), DEFAULT_MODEL),
                            null);
                }
            } catch (Exception e) {
                // 解不开不能让整个请求炸掉：先记下来，再看免费额度还在不在。
                decryptIssue = "已保存的 API Key 无法解密（服务端加密密钥可能变更过），请重新填写";
                log.warn("用户 {} 的 {} 通道 AI Key 解密失败，转入降级判定", userId, def.getProvider());
            }
        }

        // ② 平台内置 Key：只有 DeepSeek 一家，与用户的默认选择无关。
        if (!isFreeUsed(row)) {
            if (isPlatformKeyConfigured()) {
                return new AiCredential(AiChannel.FREE_TRIAL, AiProviderPreset.DEEPSEEK.getCode(),
                        platformApiKey, platformBaseUrl, platformModel, null);
            }
            return AiCredential.none("服务端未配置平台内置 AI Key（环境变量 DEEPSEEK_API_KEY），"
                    + "无法提供免费体验；请在个人中心为某个 AI 通道填写自己的 API Key");
        }

        if (decryptIssue != null) {
            return AiCredential.none(decryptIssue + "；平台免费额度也已用完");
        }
        if (def == null) {
            return AiCredential.none("还没有设置默认 AI 通道，"
                    + "请在个人中心为 DeepSeek / 智谱 / ChatGPT 任一通道填写 API Key");
        }
        return AiCredential.none("免费额度已用完，且默认通道（" + labelOf(def.getProvider())
                + "）未配置 API Key");
    }

    private static String labelOf(String providerCode) {
        AiProviderPreset preset = AiProviderPreset.ofOrNull(providerCode);
        return preset != null ? preset.getLabel() : providerCode;
    }

    /**
     * 把默认通道的 provider / base_url / model 同步回 {@code user_ai_config}。
     *
     * <p><b>为什么保留这份"冗余"</b>：那三列在 T98 之后不再是唯一真相，但它们仍有三个读者 ——
     * ① 未升级的旧版代码（回滚时）；② 运维/答辩时直接查表的 SQL；
     * ③ 旧的 {@code user_ai_config.sql} 里的默认值语义。
     * 双写的代价是一次 UPDATE，收益是"删掉新表就能干净回滚"。
     */
    private void syncLegacyProviderColumns(Long userId, String providerCode) {
        UserAiProvider def = userAiProviderService.find(userId, providerCode);
        if (def == null) {
            return;
        }
        LambdaUpdateWrapper<UserAiConfig> update = new LambdaUpdateWrapper<>();
        update.eq(UserAiConfig::getUserId, userId)
                .set(UserAiConfig::getProvider, def.getProvider())
                .set(UserAiConfig::getBaseUrl, def.getBaseUrl())
                .set(UserAiConfig::getModel, def.getModel());
        userAiConfigMapper.update(null, update);
    }

    /**
     * 原子占坑：只有把 free_used 从 0 改成 1 成功的那一个请求才算拿到免费额度。
     *
     * <p><b>必须容忍"用户还没有 user_ai_config 行"的情况</b>：行只有在用户保存过自己的
     * Key（或占过免费额度）之后才会存在，所以**全新用户第一次点 AI 功能时是没有行的**。
     * 早期版本只发 UPDATE，新用户命中 0 行就被误判成"额度已被占用"，于是免费体验
     * 永远用不上（实测：quota 接口说还有 1 次，explain 却说已用完）。
     *
     * <p>所以 UPDATE 影响 0 行时退化为 INSERT 占坑。并发安全由 {@code user_id} 的
     * <b>唯一约束</b>保证：两个并发请求只有一个能插入成功，另一个抛唯一键冲突 → 视为没抢到。
     */
    private boolean claimFreeTrial(Long userId) {
        LambdaUpdateWrapper<UserAiConfig> claim = new LambdaUpdateWrapper<>();
        claim.eq(UserAiConfig::getUserId, userId)
                .eq(UserAiConfig::getFreeUsed, 0)
                .set(UserAiConfig::getFreeUsed, 1);
        int affected = userAiConfigMapper.update(null, claim);
        if (affected > 0) {
            return true;
        }

        // 走到这里有两种可能：① 行已被别人占走（free_used=1）；② 行根本不存在。
        // 先判 ① —— 已占用就直接放弃，不要试图插入（否则会撞唯一键）。
        if (isFreeUsed(userAiConfigMapper.selectOne(
                new LambdaQueryWrapper<UserAiConfig>().eq(UserAiConfig::getUserId, userId)))) {
            log.info("用户 {} 的免费额度已被占用（并发或已用）", userId);
            return false;
        }

        // ② 行不存在 → 插入占坑。唯一键冲突 = 并发中没抢到。
        UserAiConfig created = new UserAiConfig();
        created.setUserId(userId);
        created.setProvider(DEFAULT_PROVIDER);
        created.setBaseUrl(DEFAULT_BASE_URL);
        created.setModel(DEFAULT_MODEL);
        created.setDailyQuota(0);
        // K3 顺带修掉的一处 off-by-one：这里写 1 的话，调用成功后 recordUsage 会再 +1，
        // 于是"新用户第一次成功调用"被记成 2 次。占坑只是占坑，调用还没发生，应为 0。
        created.setUsedToday(0);
        created.setLastUsedDate(LocalDate.now());
        created.setFreeUsed(1);
        try {
            userAiConfigMapper.insert(created);
            log.info("用户 {} 此前没有 AI 配置行，已新建并占用其免费额度", userId);
            return true;
        } catch (DuplicateKeyException e) {
            log.info("用户 {} 的免费额度已被并发的另一个请求占走", userId);
            return false;
        }
    }

    /** 上游失败时把免费额度退回，避免"网络抖一下，机会没了"。 */
    private void releaseFreeTrial(Long userId) {
        LambdaUpdateWrapper<UserAiConfig> release = new LambdaUpdateWrapper<>();
        release.eq(UserAiConfig::getUserId, userId)
                .set(UserAiConfig::getFreeUsed, 0);
        userAiConfigMapper.update(null, release);
        log.info("用户 {} 的 AI 调用失败，已退回其免费额度", userId);
    }

    /**
     * 每日额度判定（<b>纯函数，不查库</b>——抽成静态是为了能被离线探针直接单测）。
     *
     * <p>判定口径：{@code 0/null/负数 = 不限}；否则 {@code 今日已用 >= 配额} 即拒绝。
     * "今日已用"按 {@link #effectiveUsedToday} 算，因此跨天自动失效。
     *
     * @return {@code null} = 放行；非 {@code null} = 拒绝原因（人类可读，且明确区别于"没填 Key"）
     */
    public static String quotaRejection(Integer dailyQuota, Integer usedToday,
                                        LocalDate lastUsedDate, LocalDate today) {
        int quota = nvl(dailyQuota);
        if (quota <= QUOTA_UNLIMITED) {
            return null;
        }
        int used = effectiveUsedToday(usedToday, lastUsedDate, today);
        if (used < quota) {
            return null;
        }
        // 措辞上的两处"不许说谎"：
        // ① 重置是惰性的（下次读时按 last_used_date 折算），并没有凌晨跑的定时任务，
        //    所以写"跨过自然日后自动恢复"而不是"每日 00:00 重置"；
        // ② 当前版本的个人中心**没有**每日额度的展示与编辑入口（AiConfigUpdateRequest
        //    里就没有 dailyQuota 字段），所以不写"请到个人中心调整"——那会指向一个
        //    并不存在的按钮。如实说明只能改库，并注明 0 = 不限。
        return "今日 AI 调用已达每日上限（" + used + "/" + quota + " 次），跨过自然日后自动恢复"
                + "；当前版本没有修改入口，如需调整请联系管理员改 user_ai_config.daily_quota（填 0 = 不限）";
    }

    /**
     * "今日已用次数"的统一口径：<b>{@code last_used_date} 不是今天 ⇒ 计 0</b>。
     *
     * <p>这是 <b>K3 第 3 条验收项</b>要求的"跨日重置"依据。重置是<b>惰性</b>的：
     * 不做定时任务，而是"读的时候才折算"。所以：
     * <ul>
     *   <li>隔了三天不用，第四天第一次调用 → 这里算 0，{@link #recordUsage} 从 0 起重新计数；</li>
     *   <li>只查询额度不调用 → 库里的 {@code used_today} 仍是上次那个数，但<b>读出来</b>是 0。</li>
     * </ul>
     * 第二条正是改之前的缺陷：{@code getConfig/getQuota} 原样返回库里的 {@code used_today}，
     * 于是"昨天用了 5 次"在今天会被显示成"今日已用 5 次"（实测：user_id=54 的行
     * {@code last_used_date=2026-09-21}、{@code used_today=5}，到 09-23 仍会显示 5）。
     */
    public static int effectiveUsedToday(Integer usedToday, LocalDate lastUsedDate, LocalDate today) {
        if (lastUsedDate != null && today != null && lastUsedDate.isEqual(today)) {
            return nvl(usedToday);
        }
        return 0;
    }

    /**
     * 记录用量。跨天按 {@code last_used_date} 重置 {@code used_today}。
     *
     * <p>用显式 set 而不是 updateById：{@code used_today} 恰好要写 0 之外的合法值，
     * 而 updateById 的 null 忽略策略会让"重置为 0"这类写入不可控。
     */
    private void recordUsage(Long userId, boolean freeTrial) {
        UserAiConfig row = find(userId);
        LocalDate today = LocalDate.now();
        int usedBefore = effectiveUsedToday(
                row == null ? null : row.getUsedToday(),
                row == null ? null : row.getLastUsedDate(),
                today);

        LambdaUpdateWrapper<UserAiConfig> update = new LambdaUpdateWrapper<>();
        update.eq(UserAiConfig::getUserId, userId)
                .set(UserAiConfig::getUsedToday, usedBefore + 1)
                .set(UserAiConfig::getLastUsedDate, today);
        if (freeTrial) {
            update.set(UserAiConfig::getFreeUsed, 1);
        }
        userAiConfigMapper.update(null, update);
    }

    /** 一用户一条：没有就建一条默认配置，保证 GET 永远有稳定结构可返回。 */
    private void ensureRowExists(Long userId) {
        if (find(userId) != null) {
            return;
        }
        UserAiConfig row = new UserAiConfig();
        row.setUserId(userId);
        row.setProvider(DEFAULT_PROVIDER);
        row.setBaseUrl(DEFAULT_BASE_URL);
        row.setModel(DEFAULT_MODEL);
        row.setDailyQuota(0);
        row.setUsedToday(0);
        row.setFreeUsed(0);
        userAiConfigMapper.insert(row);
    }

    private UserAiConfig find(Long userId) {
        if (userId == null) {
            return null;
        }
        return userAiConfigMapper.selectOne(
                new LambdaQueryWrapper<UserAiConfig>().eq(UserAiConfig::getUserId, userId));
    }

    private boolean isPlatformKeyConfigured() {
        return hasText(platformApiKey);
    }

    /** 脱敏：T98 之后 Key 只存在 user_ai_provider 里，脱敏也统一走 {@code UserAiProviderService#views}。 */
    private static boolean isFreeUsed(UserAiConfig row) {
        return row != null && Integer.valueOf(1).equals(row.getFreeUsed());
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String blankToDefault(String value, String fallback) {
        return hasText(value) ? value.trim() : fallback;
    }
}
