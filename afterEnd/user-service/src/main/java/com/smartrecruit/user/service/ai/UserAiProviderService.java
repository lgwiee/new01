package com.smartrecruit.user.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.smartrecruit.user.dto.AiConfigUpdateRequest;
import com.smartrecruit.user.dto.AiProviderView;
import com.smartrecruit.user.entity.UserAiProvider;
import com.smartrecruit.user.mapper.UserAiProviderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 多 Provider 通道的存储与默认切换（T98）。
 *
 * <h3>职责边界（别把额度逻辑搬进来）</h3>
 * 本类只管"凭证与上游地址"：哪几家配了 Key、哪家是默认、Base URL / Model 是什么。
 * <b>额度（free_used / used_today / daily_quota）仍在 {@code user_ai_config}</b>，
 * 由 {@code UserAiConfigService} 负责 —— 额度与"用哪家"是两件事，
 * 混在一起会让"换服务商就把额度计数带走"这类问题再次出现。
 *
 * <h3>默认通道的唯一性：靠应用层，不指望数据库</h3>
 * "同一用户最多一个 is_default=1" 是<b>条件唯一</b>约束，MySQL 8 的唯一索引不支持 WHERE
 * （表达式索引只能对确定性表达式建，写不出"仅当 is_default=1 才唯一"）。
 * 所以由 {@link #setDefault} 用"同一事务里先清零再置一"保证：
 * 事务外看到的永远是"恰好一个默认"或"一个都没有"，不会出现两个。
 *
 * <h3>安全红线</h3>
 * 全部日志只打 provider 代码与脱敏值，<b>没有一行会打印密文或明文 Key</b>。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserAiProviderService {

    /** base_url 列宽 200，超了会抛 DataTooLongException —— 提前拦成 400。 */
    private static final int MAX_BASE_URL_LENGTH = 200;

    /** model 列宽 80。 */
    private static final int MAX_MODEL_LENGTH = 80;

    private final UserAiProviderMapper userAiProviderMapper;
    private final KeyCipherService keyCipherService;

    // ======================================================================
    // 读
    // ======================================================================

    public List<UserAiProvider> list(Long userId) {
        if (userId == null) {
            return List.of();
        }
        return userAiProviderMapper.selectList(
                new LambdaQueryWrapper<UserAiProvider>()
                        .eq(UserAiProvider::getUserId, userId)
                        .orderByAsc(UserAiProvider::getId));
    }

    public UserAiProvider find(Long userId, String providerCode) {
        if (userId == null || providerCode == null) {
            return null;
        }
        return userAiProviderMapper.selectOne(
                new LambdaQueryWrapper<UserAiProvider>()
                        .eq(UserAiProvider::getUserId, userId)
                        .eq(UserAiProvider::getProvider, providerCode.trim().toLowerCase()));
    }

    /**
     * 当前默认且<b>已启用</b>的通道；没有则返回 null。
     *
     * <p>两个刻意的过滤：
     * <ul>
     *   <li>{@code enabled=0} 的通道不参与调用 —— 否则"停用"就只是个字段；</li>
     *   <li>不在三家里白名单内的 provider 一律忽略（历史脏数据/旧前端自由输入留下的行），
     *       免得一条看不见的通道偷偷在跑。数据本身不删，用户可以在页面里重新配置。</li>
     * </ul>
     */
    public UserAiProvider findDefault(Long userId) {
        if (userId == null) {
            return null;
        }
        List<UserAiProvider> rows = userAiProviderMapper.selectList(
                new LambdaQueryWrapper<UserAiProvider>()
                        .eq(UserAiProvider::getUserId, userId)
                        .eq(UserAiProvider::getIsDefault, 1)
                        .eq(UserAiProvider::getEnabled, 1)
                        .orderByDesc(UserAiProvider::getUpdatedAt));
        for (UserAiProvider row : rows) {
            if (AiProviderPreset.ofOrNull(row.getProvider()) != null) {
                return row;
            }
        }
        return null;
    }

    /**
     * 三张卡片的视图：<b>永远返回 3 条</b>（预设顺序），用户没配过的那家也返回，
     * 只是 {@code hasKey=false} 且 baseUrl/model 取预设。
     */
    public List<AiProviderView> views(Long userId) {
        List<UserAiProvider> rows = list(userId);
        Map<String, UserAiProvider> byCode = new HashMap<>();
        for (UserAiProvider row : rows) {
            AiProviderPreset preset = AiProviderPreset.ofOrNull(row.getProvider());
            if (preset != null) {
                byCode.put(preset.getCode(), row);
            }
        }

        List<AiProviderView> out = new ArrayList<>(AiProviderPreset.values().length);
        for (AiProviderPreset preset : AiProviderPreset.values()) {
            UserAiProvider row = byCode.get(preset.getCode());
            AiProviderView view = new AiProviderView();
            view.setProvider(preset.getCode());
            view.setLabel(preset.getLabel());
            view.setBaseUrl(row != null && hasText(row.getBaseUrl())
                    ? row.getBaseUrl() : preset.getPresetBaseUrl());
            view.setModel(row != null && hasText(row.getModel())
                    ? row.getModel() : preset.getPresetModel());
            view.setHasKey(row != null && hasText(row.getApiKeyCipher()));
            view.setApiKeyMasked(mask(row));
            // 没有行 = 未配置 = 视为启用（它只是还没被配过，不是被停用）
            view.setEnabled(row == null || !Integer.valueOf(0).equals(row.getEnabled()));
            view.setDefault(row != null && Integer.valueOf(1).equals(row.getIsDefault()));
            view.setPresetBaseUrl(preset.getPresetBaseUrl());
            view.setPresetModel(preset.getPresetModel());
            out.add(view);
        }
        return out;
    }

    /** 默认通道的 provider 代码；没有默认时返回 null。 */
    public String defaultProviderCode(Long userId) {
        UserAiProvider row = findDefault(userId);
        return row == null ? null : row.getProvider();
    }

    // ======================================================================
    // 写
    // ======================================================================

    /**
     * 保存某个通道（不存在则新建）。
     *
     * @param baseUrl 非空则覆盖，留空沿用已保存值/预设
     * @param model   同上
     * @param apiKey  <b>三态</b>：{@code null}/{@code __CLEAR__}=清除，空串=不改，其它=覆盖
     * @param makeDefault 是否顺便设为默认（旧 PUT 走 true：它就是"保存当前配置"的语义）
     */
    public void save(Long userId, String providerCode, String baseUrl, String model,
                     String apiKey, boolean makeDefault) {
        AiProviderPreset preset = AiProviderPreset.of(providerCode);
        UserAiProvider existing = find(userId, preset.getCode());

        String effectiveBaseUrl = hasText(baseUrl) ? validateBaseUrl(baseUrl)
                : (existing != null && hasText(existing.getBaseUrl())
                ? existing.getBaseUrl() : preset.getPresetBaseUrl());
        String effectiveModel = hasText(model) ? validateModel(model)
                : (existing != null && hasText(existing.getModel())
                ? existing.getModel() : preset.getPresetModel());

        // T100：**只有 __CLEAR__ 才清除**。null 与空串在这里同义 = "不动这把 Key"。
        // 改前 null 也算清除，而 JSON 字段缺失就是 null，于是
        // {"model":"deepseek-chat"} 会把用户配好的 Key 一起清掉（真实事故）。
        // 详见 AiConfigUpdateRequest 的类注释。
        boolean touchKey = false;
        String cipher = null;
        if (apiKey != null && AiConfigUpdateRequest.CLEAR_FLAG.equals(apiKey.trim())) {
            touchKey = true;
            log.info("用户 {} 清除 {} 通道的 Key", userId, preset.getCode());
        } else if (apiKey != null && !apiKey.isBlank()) {
            touchKey = true;
            cipher = keyCipherService.encrypt(apiKey.trim());
            // 只记脱敏值：日志里出现完整 Key 是验收红线。
            log.info("用户 {} 保存 {} 通道的 Key（{}）",
                    userId, preset.getCode(), KeyCipherService.mask(apiKey.trim()));
        } else {
            log.debug("用户 {} 保存 {} 通道时未携带 Key（null/空串），保持原 Key 不变",
                    userId, preset.getCode());
        }

        boolean firstChannel = list(userId).isEmpty();
        LocalDateTime now = LocalDateTime.now();

        if (existing == null) {
            UserAiProvider row = new UserAiProvider();
            row.setUserId(userId);
            row.setProvider(preset.getCode());
            row.setBaseUrl(effectiveBaseUrl);
            row.setModel(effectiveModel);
            row.setApiKeyCipher(touchKey ? cipher : null);
            row.setEnabled(1);
            row.setIsDefault(makeDefault || firstChannel ? 1 : 0);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            try {
                if (row.getIsDefault() == 1) {
                    clearDefaults(userId);
                }
                userAiProviderMapper.insert(row);
                log.info("用户 {} 新增 {} 通道（默认={}）", userId, preset.getCode(), row.getIsDefault());
                return;
            } catch (DuplicateKeyException e) {
                // 并发下同一 (user_id, provider) 被插了两次：退化成更新，不要让用户看到 500。
                existing = find(userId, preset.getCode());
                if (existing == null) {
                    throw e;
                }
            }
        }

        LambdaUpdateWrapper<UserAiProvider> update = new LambdaUpdateWrapper<>();
        update.eq(UserAiProvider::getId, existing.getId())
                .set(UserAiProvider::getBaseUrl, effectiveBaseUrl)
                .set(UserAiProvider::getModel, effectiveModel)
                .set(UserAiProvider::getUpdatedAt, now);
        if (touchKey) {
            // 显式 set：updateById 会忽略 null，用它会"清除 Key"静默失效。
            update.set(UserAiProvider::getApiKeyCipher, cipher);
        }
        userAiProviderMapper.update(null, update);
        log.info("用户 {} 更新 {} 通道（baseUrl={}，model={}，改Key={}）",
                userId, preset.getCode(), effectiveBaseUrl, effectiveModel, touchKey);

        if (makeDefault && !isDefaultRow(existing)) {
            // 这里刻意不复用 setDefault()：同类内部调用走不到 Spring 代理，@Transactional 不生效，
            // 不如把"先清零再置一"就地写清楚，行为一眼可见。
            clearDefaults(userId);
            LambdaUpdateWrapper<UserAiProvider> markDefault = new LambdaUpdateWrapper<>();
            markDefault.eq(UserAiProvider::getId, existing.getId())
                    .set(UserAiProvider::getIsDefault, 1);
            userAiProviderMapper.update(null, markDefault);
            log.info("用户 {} 的默认通道随保存切到了 {}", userId, preset.getCode());
        }
    }

    /** 只清 Key、保留行（hasKey 会在下一次 GET 里变成 false）。 */
    public void clearKey(Long userId, String providerCode) {
        AiProviderPreset preset = AiProviderPreset.of(providerCode);
        UserAiProvider existing = find(userId, preset.getCode());
        if (existing == null) {
            // 本来就没有 Key，直接返回成功：删除是幂等的，不该因为"没配过"报错。
            log.info("用户 {} 的 {} 通道本来就没有 Key，无需清除", userId, preset.getCode());
            return;
        }
        LambdaUpdateWrapper<UserAiProvider> update = new LambdaUpdateWrapper<>();
        update.eq(UserAiProvider::getId, existing.getId())
                .set(UserAiProvider::getApiKeyCipher, null)
                .set(UserAiProvider::getUpdatedAt, LocalDateTime.now());
        userAiProviderMapper.update(null, update);
        log.info("用户 {} 已清除 {} 通道的 Key（保留通道行）", userId, preset.getCode());
    }

    /**
     * 切换默认通道。<b>先清零再置一</b>，两步在同一事务里，
     * 保证任何时刻都不存在"两个默认"。
     *
     * <p>目标通道不存在时会按预设建一条空行 —— "设为默认"这个动作本身不依赖
     * 用户先保存过什么，只是它会显示为"未配置"，用户接着填 Key 即可。
     */
    @Transactional
    public void setDefault(Long userId, String providerCode) {
        AiProviderPreset preset = AiProviderPreset.of(providerCode);
        ensureRow(userId, preset);

        clearDefaults(userId);

        LambdaUpdateWrapper<UserAiProvider> update = new LambdaUpdateWrapper<>();
        update.eq(UserAiProvider::getUserId, userId)
                .eq(UserAiProvider::getProvider, preset.getCode())
                .set(UserAiProvider::getIsDefault, 1)
                .set(UserAiProvider::getUpdatedAt, LocalDateTime.now());
        userAiProviderMapper.update(null, update);
        log.info("用户 {} 的默认 AI 通道已切换为 {}", userId, preset.getCode());
    }

    /** 保证某通道有行（没有就按预设建一条空行，is_default=0）。 */
    public void ensureRow(Long userId, AiProviderPreset preset) {
        if (find(userId, preset.getCode()) != null) {
            return;
        }
        UserAiProvider row = new UserAiProvider();
        row.setUserId(userId);
        row.setProvider(preset.getCode());
        row.setBaseUrl(preset.getPresetBaseUrl());
        row.setModel(preset.getPresetModel());
        row.setEnabled(1);
        row.setIsDefault(0);
        row.setCreatedAt(LocalDateTime.now());
        row.setUpdatedAt(LocalDateTime.now());
        try {
            userAiProviderMapper.insert(row);
        } catch (DuplicateKeyException e) {
            // 并发建行，别人已经建好了，忽略。
            log.debug("用户 {} 的 {} 通道已存在（并发新建）", userId, preset.getCode());
        }
    }

    // ======================================================================
    // 加解密/脱敏的薄封装（明文只在这一层短暂出现）
    // ======================================================================

    /** 解密某通道的 Key；没有 Key 或解不开都返回 null（调用方据此降级）。 */
    public String decryptKey(UserAiProvider row) {
        if (row == null || !hasText(row.getApiKeyCipher())) {
            return null;
        }
        try {
            return keyCipherService.decrypt(row.getApiKeyCipher());
        } catch (Exception e) {
            log.warn("用户 {} 的 {} 通道 Key 解密失败（app.crypto.key 可能被更换过）",
                    row.getUserId(), row.getProvider());
            return null;
        }
    }

    /** 脱敏值；解不开时返回 {@code ****}，绝不把密文透出去。 */
    private String mask(UserAiProvider row) {
        if (row == null || !hasText(row.getApiKeyCipher())) {
            return null;
        }
        try {
            return KeyCipherService.mask(keyCipherService.decrypt(row.getApiKeyCipher()));
        } catch (Exception e) {
            return "****";
        }
    }

    // ======================================================================
    // 校验与工具
    // ======================================================================

    /**
     * Base URL 校验：<b>必须 https</b>。
     *
     * <p>为什么不再允许 http：Key 走 Authorization 头明文传输，
     * http 等于把 Key 交给链路上每一个能抓包的人。工单明确要求 http 直接 400。
     * 本地自建（Ollama 等）确实常见 http，但本项目不支持 —— 遇到时把话说清楚，
     * 而不是默默接受然后让用户在"Key 好像被抓了"这件事上毫无线索。
     */
    public static String validateBaseUrl(String baseUrl) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        if (url.isEmpty()) {
            throw new IllegalArgumentException("Base URL 不能为空");
        }
        if (!url.startsWith("https://")) {
            throw new IllegalArgumentException(
                    "Base URL 必须以 https:// 开头（http 会把 API Key 明文暴露在链路上，本项目不接受）");
        }
        if (url.length() > MAX_BASE_URL_LENGTH) {
            throw new IllegalArgumentException("Base URL 过长（最多 " + MAX_BASE_URL_LENGTH + " 字符）");
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.length() <= "https://".length()) {
            throw new IllegalArgumentException("Base URL 不完整，需要形如 https://api.deepseek.com");
        }
        return url;
    }

    public static String validateModel(String model) {
        String value = model == null ? "" : model.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Model 不能为空");
        }
        if (value.length() > MAX_MODEL_LENGTH) {
            throw new IllegalArgumentException("Model 过长（最多 " + MAX_MODEL_LENGTH + " 字符）");
        }
        return value;
    }

    private void clearDefaults(Long userId) {
        LambdaUpdateWrapper<UserAiProvider> clear = new LambdaUpdateWrapper<>();
        clear.eq(UserAiProvider::getUserId, userId)
                .eq(UserAiProvider::getIsDefault, 1)
                .set(UserAiProvider::getIsDefault, 0);
        userAiProviderMapper.update(null, clear);
    }

    private static boolean isDefaultRow(UserAiProvider row) {
        return row != null && Integer.valueOf(1).equals(row.getIsDefault());
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
