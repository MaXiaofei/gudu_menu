package com.gudu.xsd.modules.featureswitch.application;

import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureSwitch;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import com.gudu.xsd.modules.featureswitch.domain.repository.FeatureSwitchRepository;
import com.gudu.xsd.modules.identity.application.AccountQueryApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 咕嘟助手 / 问咕嘟紧急关停开关：默认开、按 key 隔离、切换留痕、短缓存与失效。 */
class FeatureSwitchAppServiceTest {

    static class FakeRepo implements FeatureSwitchRepository {
        final Map<String, FeatureSwitch> state = new ConcurrentHashMap<>();
        final List<FeatureSwitch> logs = new ArrayList<>();
        int loads;
        boolean failing;

        @Override
        public Optional<FeatureSwitch> load(String key) {
            loads++;
            if (failing) throw new IllegalStateException("db down");
            return Optional.ofNullable(state.get(key));
        }

        @Override
        public void save(FeatureSwitch s) {
            state.put(s.key(), s);
            logs.add(0, s);
        }

        @Override
        public List<FeatureSwitch> recentChanges(String key, int limit) {
            return logs.stream().filter(l -> l.key().equals(key)).limit(limit).toList();
        }
    }

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-10-26T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.ofHours(8);
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }
    }

    FakeRepo repo;
    MutableClock clock;
    FeatureSwitchAppService svc;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        repo = new FakeRepo();
        clock = new MutableClock();
        ObjectProvider<AccountQueryApi> accounts = mock(ObjectProvider.class);
        when(accounts.getIfAvailable()).thenReturn(null); // 无账号服务时操作人昵称为空
        svc = new FeatureSwitchAppService(repo, accounts, clock);
    }

    static final Platform MP = Platform.MP;
    static final Platform APP = Platform.APP;

    @Test
    void 库里无记录_AI小程序默认全开App默认全关_页面入口两端默认开() {
        for (FeatureKey f : FeatureKey.aiKeys()) {
            assertThat(svc.isEnabled(f, MP)).isTrue();
            assertThat(svc.isEnabled(f, APP)).isFalse();
        }
        for (FeatureKey f : FeatureKey.entryKeys()) {
            assertThat(svc.isEnabled(f, MP)).isTrue();
            assertThat(svc.isEnabled(f, APP)).isTrue();
        }
        var mp = svc.publicStatus(MP);
        assertThat(mp.agentChat() && mp.cookAsk() && mp.vision() && mp.mealPlan() && mp.estimate() && mp.postText()).isTrue();
        assertThat(mp.recipeWrite() && mp.dishDrafts() && mp.shoppingShare() && mp.review()).isTrue();
        var app = svc.publicStatus(APP);
        assertThat(app.agentChat() || app.cookAsk() || app.vision() || app.mealPlan() || app.estimate() || app.postText())
                .isFalse();
        assertThat(app.recipeWrite() && app.dishDrafts() && app.shoppingShare() && app.review())
                .as("页面入口与 AI 独立，App 默认也开").isTrue();
        // 13 类 × 2 端 = 26 行
        assertThat(svc.viewAll()).hasSize(27).allMatch(v -> v.updatedBy() == null);
    }

    @Test
    void 读库失败且从未读到_按端默认_小程序开App关_读到过则沿用() {
        repo.failing = true;
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isFalse();
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, APP)).isFalse();
        // 已读到过 App 开：TTL 过后读库失败沿用上次值
        repo.failing = false;
        svc.set(7L, "agent.chat.enabled.app", true, null);
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, APP)).isTrue();
        clock.advance(FeatureSwitchAppService.CACHE_TTL.plusSeconds(1));
        repo.failing = true;
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, APP)).isTrue();
    }

    @Test
    void 新增两类的键与类别名() {
        assertThat(FeatureKey.ESTIMATE.key(MP)).isEqualTo("ai.estimate.enabled.mp");
        assertThat(FeatureKey.ESTIMATE.category()).isEqualTo("estimate");
        assertThat(FeatureKey.POST_TEXT.key(APP)).isEqualTo("ai.post_text.enabled.app");
        assertThat(FeatureKey.POST_TEXT.category()).isEqualTo("postText");
        assertThat(FeatureKey.ESTIMATE.label()).isEqualTo("营养估算");
        assertThat(FeatureKey.POST_TEXT.label()).isEqualTo("AI 帮写");
    }

    @Test
    void 页面入口七项_键与默认值与AI独立() {
        assertThat(FeatureKey.entryKeys()).extracting(FeatureKey::category)
                .containsExactly("recipeWrite", "dishDrafts", "shoppingShare", "review", "share", "together",
                        "familyInvite");
        assertThat(FeatureKey.RECIPE_WRITE.key(MP)).isEqualTo("entry.recipe_write.enabled.mp");
        assertThat(FeatureKey.REVIEW.key(MP)).isEqualTo("entry.review.enabled.mp");
        assertThat(FeatureKey.SHARE.key(MP)).isEqualTo("entry.share.enabled.mp");
        assertThat(FeatureKey.TOGETHER.key(MP)).isEqualTo("entry.together.enabled.mp");
        assertThat(FeatureKey.FAMILY_INVITE.key(MP)).isEqualTo("entry.family_invite.enabled.mp");
        assertThat(FeatureKey.RECIPE_WRITE.defaultEnabled(MP)).isTrue();
        assertThat(FeatureKey.RECIPE_WRITE.defaultEnabled(APP)).isTrue();
        assertThat(FeatureKey.REVIEW.defaultEnabled(APP)).isTrue();
        assertThat(FeatureKey.AGENT_CHAT.defaultEnabled(APP)).isFalse();

        svc.set(7L, "entry.recipe_write.enabled.mp", false, "提审要求");
        svc.set(7L, "entry.review.enabled.mp", false, "提审要求");
        svc.set(7L, "entry.share.enabled.mp", false, "提审要求");
        svc.set(7L, "entry.together.enabled.mp", false, "提审要求");
        svc.set(7L, "entry.family_invite.enabled.mp", false, "提审要求");
        assertThat(svc.publicStatus(MP).review()).isFalse();
        assertThat(svc.publicStatus(MP).share()).isFalse();
        assertThat(svc.publicStatus(MP).together()).isFalse();
        assertThat(svc.publicStatus(MP).familyInvite()).isFalse();
        assertThat(svc.publicStatus(APP).review()).as("另一端不受影响").isTrue();
        assertThat(svc.publicStatus(APP).share()).isTrue();
        assertThat(svc.publicStatus(APP).together()).isTrue();
        assertThat(svc.publicStatus(APP).familyInvite()).isTrue();
        assertThat(svc.publicStatus(MP).recipeWrite()).isFalse();
        assertThat(svc.publicStatus(MP).dishDrafts()).isTrue();
        assertThat(svc.publicStatus(MP).shoppingShare()).isTrue();
        assertThat(svc.publicStatus(APP).recipeWrite()).as("另一端不受影响").isTrue();
        assertThat(svc.publicStatus(MP).agentChat()).as("AI 不受影响").isTrue();
    }

    @Test
    void 端识别_小程序头为mp_其余含缺省为app() {
        assertThat(Platform.fromClientHeader("mp-weixin")).isEqualTo(MP);
        assertThat(Platform.fromClientHeader(" MP-WEIXIN ")).isEqualTo(MP);
        assertThat(Platform.fromClientHeader(null)).isEqualTo(APP);
        assertThat(Platform.fromClientHeader("")).isEqualTo(APP);
        assertThat(Platform.fromClientHeader("flutter")).isEqualTo(APP);
    }

    @Test
    void 键带端后缀() {
        assertThat(FeatureKey.AGENT_CHAT.key(MP)).isEqualTo("agent.chat.enabled.mp");
        assertThat(FeatureKey.VISION.key(APP)).isEqualTo("ai.vision.enabled.app");
        assertThat(FeatureKey.MEAL_PLAN.key(MP)).isEqualTo("ai.mealplan.enabled.mp");
        assertThat(FeatureKey.resolve("ai.mealplan.enabled.app").orElseThrow().platform()).isEqualTo(APP);
        assertThat(FeatureKey.resolve("agent.chat.enabled")).as("旧键无端后缀不再可切换").isEmpty();
    }

    @Test
    void 类别与端互不影响() {
        svc.set(7L, "agent.chat.enabled.mp", false, "内容风险");
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isFalse();
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, APP)).as("另一端不受影响（App 默认关）").isFalse();
        assertThat(svc.isEnabled(FeatureKey.AGENT_COOK_ASK, MP)).isTrue();
        assertThat(svc.publicStatus(MP).agentChat()).isFalse();
        assertThat(svc.publicStatus(MP).cookAsk()).isTrue();
        assertThat(svc.publicStatus(APP).agentChat()).isFalse();

        svc.set(7L, "ai.vision.enabled.app", true, null);
        svc.set(7L, "ai.mealplan.enabled.app", true, null);
        assertThat(svc.publicStatus(APP).vision()).isTrue();
        svc.set(7L, "ai.vision.enabled.app", false, "审核");
        assertThat(svc.publicStatus(APP).vision()).isFalse();
        assertThat(svc.publicStatus(MP).vision()).isTrue();
        assertThat(svc.publicStatus(APP).mealPlan()).isTrue();
    }

    @Test
    void 关闭立即生效_记录操作人时间原因_再打开() {
        assertThat(svc.isEnabled(FeatureKey.AGENT_COOK_ASK, MP)).isTrue(); // 先缓存「开」
        var v = svc.set(7L, "agent.cook_ask.enabled.mp", false, "  出现违规内容  ");
        assertThat(svc.isEnabled(FeatureKey.AGENT_COOK_ASK, MP)).as("本实例切换立即生效").isFalse();
        assertThat(v.enabled()).isFalse();
        assertThat(v.label()).isEqualTo("问咕嘟");
        assertThat(v.category()).isEqualTo("cookAsk");
        assertThat(v.platform()).isEqualTo("mp");
        assertThat(v.updatedBy()).isEqualTo(7L);
        assertThat(v.updatedAt()).isEqualTo(LocalDateTime.of(2026, 10, 26, 18, 0));
        assertThat(v.reason()).isEqualTo("出现违规内容");

        clock.advance(Duration.ofMinutes(5));
        svc.set(7L, "agent.cook_ask.enabled.mp", true, null);
        assertThat(svc.isEnabled(FeatureKey.AGENT_COOK_ASK, MP)).isTrue();
        assertThat(svc.view(FeatureKey.AGENT_COOK_ASK, MP).recentChanges()).extracting(FeatureSwitch::enabled)
                .containsExactly(true, false);
    }

    @Test
    void 一键关闭某端全部_逐个留痕_另一端不动() {
        var views = svc.setAll(7L, "mp", false, "提审要求");
        assertThat(views).hasSize(1).allMatch(v -> !v.enabled() && v.platform().equals("mp"));
        assertThat(repo.logs).hasSize(1).allMatch(l -> l.key().endsWith(".mp") && "提审要求".equals(l.reason()));
        for (FeatureKey f : FeatureKey.aiKeys()) {
            assertThat(svc.isEnabled(f, MP)).isFalse();
            assertThat(svc.isEnabled(f, APP)).isFalse(); // App 默认关，不受影响
        }
        for (FeatureKey f : FeatureKey.entryKeys()) {
            assertThat(svc.isEnabled(f, MP)).as("一键关 AI 不影响页面入口").isTrue();
        }
        svc.setAll(7L, "mp", true, null);
        for (FeatureKey f : FeatureKey.aiKeys()) assertThat(svc.isEnabled(f, MP)).isTrue();
    }

    @Test
    void 总控关闭不能被子项打开_恢复保留原值_读取失败关闭() {
        svc.set(7L, FeatureKey.VISION.key(MP), false, "测试");
        svc.setAll(7L, "mp", false, "关停");
        svc.set(7L, FeatureKey.AGENT_CHAT.key(MP), true, null);
        var status = svc.publicStatus(MP);
        assertThat(status.aiMaster() || status.agentChat() || status.vision()).isFalse();
        assertThat(status.familyInvite()).isTrue();
        svc.setAll(7L, "mp", true, null);
        assertThat(svc.publicStatus(MP).agentChat()).isTrue();
        assertThat(svc.publicStatus(MP).vision()).isFalse();
        repo.failing = true;
        assertThat(svc.miniAiEnabled()).isFalse();
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isFalse();
    }

    @Test
    void 一键关闭_必须填原因_未知端拒绝() {
        assertThatThrownBy(() -> svc.setAll(7L, "mp", false, " ")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.setAll(7L, "web", true, null)).isInstanceOf(BizException.class);
        assertThat(repo.logs).isEmpty();
    }

    @Test
    void 关停必须填原因_未知key拒绝() {
        assertThatThrownBy(() -> svc.set(7L, "agent.chat.enabled.mp", false, "  "))
                .isInstanceOf(BizException.class).hasMessageContaining("原因");
        assertThatThrownBy(() -> svc.set(7L, "no.such.key", true, null)).isInstanceOf(BizException.class);
        assertThat(repo.logs).isEmpty();
    }

    @Test
    void 缓存TTL内沿用_过期后读到新值_且不超过30秒() {
        assertThat(FeatureSwitchAppService.CACHE_TTL).isLessThanOrEqualTo(Duration.ofSeconds(30));
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isTrue();
        int loads = repo.loads;
        repo.state.put("agent.chat.enabled.mp",
                FeatureSwitch.change("agent.chat.enabled.mp", false, 9L, null, null, "别的实例"));

        clock.advance(FeatureSwitchAppService.CACHE_TTL.minusSeconds(1));
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isTrue();
        assertThat(repo.loads).isEqualTo(loads + 1); // 总控实时读取，子项命中缓存

        clock.advance(Duration.ofSeconds(1));
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isFalse();
    }

    @Test
    void 读库失败_沿用上次已知值_从未读到视为开() {
        repo.failing = true;
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).as("总控读取失败关闭").isFalse();
        repo.failing = false;
        clock.advance(Duration.ofMinutes(1));
        svc.set(7L, "agent.chat.enabled.mp", false, "测试");
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).isFalse(); // 读到并缓存「关」
        clock.advance(Duration.ofMinutes(1));
        repo.failing = true;
        assertThat(svc.isEnabled(FeatureKey.AGENT_CHAT, MP)).as("关着的继续关着").isFalse();
    }
}
