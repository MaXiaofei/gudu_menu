package com.gudu.xsd.modules.featureswitch.application;

import cn.dev33.satoken.stp.StpUtil;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.featureswitch.interfaces.FeatureSwitchAdminController;
import com.gudu.xsd.modules.identity.application.AccountQueryApi;
import com.gudu.xsd.modules.identity.interfaces.OperatorGuardAspect;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ShutdownAccessTest {
    @Test
    void ordinaryAccountCannotStopOrRestoreEvenWithValidReason() {
        var service = mock(FeatureSwitchAppService.class);
        var accounts = mock(AccountQueryApi.class);
        when(accounts.isOperator(17L)).thenReturn(false);
        var factory = new AspectJProxyFactory(new FeatureSwitchAdminController(service));
        factory.addAspect(new OperatorGuardAspect(accounts));
        FeatureSwitchAdminController admin = factory.getProxy();
        try (var login = mockStatic(StpUtil.class)) {
            login.when(StpUtil::getLoginIdAsLong).thenReturn(17L);
            var req = new FeatureSwitchAdminController.BatchReq();
            req.setPlatform("mp");
            req.setReason("隔离演练");
            for (boolean enabled : new boolean[]{false, true}) {
                req.setEnabled(enabled);
                assertThrows(BizException.class, () -> admin.setAll(req));
            }
            verify(accounts, times(2)).isOperator(17L);
            verifyNoInteractions(service);
        }
    }
}
