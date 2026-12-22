package com.gudu.xsd.modules.featureswitch.application;

import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureSwitch;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import com.gudu.xsd.modules.featureswitch.domain.repository.FeatureSwitchRepository;
import com.gudu.xsd.modules.identity.application.AccountQueryApi;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按 switch_key 通用的紧急关停开关服务。
 *
 * <p>两组开关：
 * <ul>
 *   <li>生成式 AI（咕嘟助手、问咕嘟、拍照识别、一周餐程、营养估算、AI 帮写）：开关行缺失时小程序默认开、App 默认关；</li>
 *   <li>页面入口（写菜谱、草稿箱、采购清单分享、评价、分享、一起吃、家庭邀请）：与 AI 独立，开关行缺失时两端默认开，关停时客户端隐藏入口。</li>
 * </ul>
 *
 * <p>只用于出现内容风险 / 审核要求时一键关闭。
 * 小程序智能总控每次独立读取，失败时关闭。子项读取使用进程内短缓存 {@link #CACHE_TTL}：本实例切换立即生效，其他实例最迟 TTL 后生效。
 * 小程序智能子项读取异常时关闭。普通入口和其他客户端仍保留原回退策略。
 */
@Slf4j
@Service
public class FeatureSwitchAppService {

    public static final Duration CACHE_TTL = Duration.ofSeconds(15);
    public static final int RECENT_CHANGES = 10;
    public static final String MINI_AI_MASTER = "ai.master.enabled.mp";

    /** 每次读取总控，读取失败时禁止智能调用。 */
    public boolean miniAiEnabled() {
        try {
            return repository.loadLatest(MINI_AI_MASTER).map(FeatureSwitch::enabled).orElse(true);
        } catch (RuntimeException e) {
            log.warn("读取小程序智能功能总控失败，暂停智能功能");
            return false;
        }
    }

    private final FeatureSwitchRepository repository;
    private final ObjectProvider<AccountQueryApi> accounts;
    private final Clock clock;

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public FeatureSwitchAppService(FeatureSwitchRepository repository, ObjectProvider<AccountQueryApi> accounts,
                                   Clock clock) {
        this.repository = repository;
        this.accounts = accounts;
        this.clock = clock;
    }

    private record Cached(boolean enabled, Instant expiresAt) {
    }

    /**
     * 管理后台：一个（类别 × 端）开关的当前状态与最近修改记录。
     *
     * @param key      完整 switch_key（带端后缀）
     * @param category 类别名：agentChat / cookAsk / vision / mealPlan / estimate / postText
     * @param label    类别中文名
     * @param platform 端：mp / app
     */
    public record SwitchView(String key, String category, String label, String platform, boolean enabled,
                             Long updatedBy, String updatedByName, LocalDateTime updatedAt, String reason,
                             List<FeatureSwitch> recentChanges) {
    }

    /** 用户侧只读状态（按请求端；客户端据此隐藏入口）。前六项为 AI，后七项为与 AI 独立的页面入口。 */
    public record PublicStatus(boolean agentChat, boolean cookAsk, boolean vision, boolean mealPlan,
                              boolean estimate, boolean postText, boolean recipeWrite, boolean dishDrafts,
                              boolean shoppingShare, boolean review, boolean share, boolean together,
                              boolean familyInvite, boolean aiMaster) {
    }

    /** 是否开放（带短缓存，拦截判定用）。 */
    public boolean isEnabled(FeatureKey feature, Platform platform) {
        if (feature.group() == FeatureKey.Group.AI && platform == Platform.MP && !miniAiEnabled()) return false;
        return childEnabled(feature, platform);
    }

    private boolean childEnabled(FeatureKey feature, Platform platform) {
        String key = feature.key(platform);
        Instant now = clock.instant();
        Cached c = cache.get(key);
        if (c != null && now.isBefore(c.expiresAt())) return c.enabled();
        boolean enabled;
        try {
            enabled = repository.load(key).map(FeatureSwitch::enabled).orElse(feature.defaultEnabled(platform));
        } catch (RuntimeException e) {
            enabled = feature.group() == FeatureKey.Group.AI && platform == Platform.MP ? false : c == null ? feature.defaultEnabled(platform) : c.enabled();
            log.warn("读取开关 {} 失败，沿用 {}：{}", key, enabled ? "开" : "关", e.getMessage());
        }
        cache.put(key, new Cached(enabled, now.plus(CACHE_TTL)));
        return enabled;
    }

    /** 用户侧只读状态（该端）。 */
    public PublicStatus publicStatus(Platform platform) {
        boolean master = platform != Platform.MP || miniAiEnabled();
        return new PublicStatus(master && childEnabled(FeatureKey.AGENT_CHAT, platform),
                master && childEnabled(FeatureKey.AGENT_COOK_ASK, platform),
                master && childEnabled(FeatureKey.VISION, platform),
                master && childEnabled(FeatureKey.MEAL_PLAN, platform),
                master && childEnabled(FeatureKey.ESTIMATE, platform),
                master && childEnabled(FeatureKey.POST_TEXT, platform),
                childEnabled(FeatureKey.RECIPE_WRITE, platform), childEnabled(FeatureKey.DISH_DRAFTS, platform),
                childEnabled(FeatureKey.SHOPPING_SHARE, platform), childEnabled(FeatureKey.REVIEW, platform),
                childEnabled(FeatureKey.SHARE, platform), childEnabled(FeatureKey.TOGETHER, platform),
                childEnabled(FeatureKey.FAMILY_INVITE, platform), master);
    }

    /** 管理后台：全部开关（AI + 页面入口，类别 × 端，不走缓存）。 */
    public List<SwitchView> viewAll() {
        var rows = new java.util.ArrayList<SwitchView>();
        rows.add(masterView());
        Arrays.stream(FeatureKey.values()).forEach(f -> Arrays.stream(Platform.values()).forEach(p -> rows.add(view(f, p))));
        return rows;
    }

    private SwitchView masterView() {
        FeatureSwitch s = repository.load(MINI_AI_MASTER).orElse(FeatureSwitch.defaultFor(MINI_AI_MASTER, true));
        return new SwitchView(MINI_AI_MASTER, "aiMaster", "小程序智能功能", "mp", s.enabled(),
                s.updatedBy(), s.updatedByName(), s.updatedAt(), s.reason(), repository.recentChanges(MINI_AI_MASTER, RECENT_CHANGES));
    }

    public SwitchView view(FeatureKey feature, Platform platform) {
        String key = feature.key(platform);
        FeatureSwitch s = repository.load(key).orElse(FeatureSwitch.defaultFor(key, feature.defaultEnabled(platform)));
        return new SwitchView(key, feature.category(), feature.label(), platform.code(), s.enabled(), s.updatedBy(),
                s.updatedByName(), s.updatedAt(), s.reason(), repository.recentChanges(key, RECENT_CHANGES));
    }

    /** 管理后台：切换（记录操作人、时间、原因），本实例缓存立即失效。switchKey 为带端后缀的完整键。 */
    @Transactional(rollbackFor = Exception.class)
    public SwitchView set(Long operatorId, String switchKey, boolean enabled, String reason) {
        if (MINI_AI_MASTER.equals(switchKey)) {
            if (!enabled && (reason == null || reason.isBlank())) throw new BizException("关停请填写原因");
            repository.save(FeatureSwitch.change(switchKey, enabled, operatorId, operatorName(operatorId),
                    LocalDateTime.now(clock), reason));
            return masterView();
        }
        FeatureKey.Resolved r = FeatureKey.resolve(switchKey).orElseThrow(() -> new BizException("未知的功能开关"));
        FeatureKey feature = r.feature();
        if (!enabled && (reason == null || reason.isBlank())) {
            throw new BizException("关停" + r.platform().label() + feature.label() + "请填写原因");
        }
        FeatureSwitch next = FeatureSwitch.change(switchKey, enabled, operatorId, operatorName(operatorId),
                LocalDateTime.now(clock), reason);
        repository.save(next);
        // 提交后再失效缓存：避免并发请求在提交前读到旧值又缓存一个 TTL
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.remove(switchKey);
                }
            });
        }
        cache.remove(switchKey);
        log.warn("开关 {} 切换为 {}，操作人 {}({})，原因：{}", switchKey, enabled ? "开" : "关", next.updatedByName(),
                operatorId, next.reason());
        return view(feature, r.platform());
    }

    /** 管理后台：小程序只切换总控并保留子项；其他客户端按原有逻辑逐项操作。 */
    @Transactional(rollbackFor = Exception.class)
    public List<SwitchView> setAll(Long operatorId, String platformCode, boolean enabled, String reason) {
        Platform platform = Platform.ofCode(platformCode).orElseThrow(() -> new BizException("未知的端"));
        if (!enabled && (reason == null || reason.isBlank())) throw new BizException("关停请填写原因");
        if (platform == Platform.MP) {
            set(operatorId, MINI_AI_MASTER, enabled, reason);
            return List.of(masterView());
        }
        return FeatureKey.aiKeys().stream()
                .map(f -> set(operatorId, f.key(platform), enabled, reason)).toList();
    }

    private String operatorName(Long operatorId) {
        AccountQueryApi api = accounts.getIfAvailable();
        if (api == null) return null;
        try {
            var v = api.views(List.of(operatorId)).get(operatorId);
            return v == null ? null : v.nickname();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
