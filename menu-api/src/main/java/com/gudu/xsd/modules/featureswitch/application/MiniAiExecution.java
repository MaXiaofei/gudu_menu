package com.gudu.xsd.modules.featureswitch.application;

import com.gudu.xsd.common.web.ClientSource;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.function.Supplier;

/** 异步执行时显式携带端信息，避免线程池丢失请求来源。 */
public final class MiniAiExecution {
    private static final ThreadLocal<Platform> PLATFORM = new ThreadLocal<>();

    private MiniAiExecution() {}

    public static Platform platform() {
        Platform current = PLATFORM.get();
        if (current != null) return current;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a)
            return Platform.fromClientHeader(a.getRequest().getHeader(ClientSource.HEADER));
        return Platform.APP;
    }

    public static <T> T with(Platform platform, Supplier<T> action) {
        Platform previous = PLATFORM.get();
        PLATFORM.set(platform);
        try {
            return action.get();
        } finally {
            if (previous == null) PLATFORM.remove(); else PLATFORM.set(previous);
        }
    }

    public static void run(Platform platform, Runnable action) {
        with(platform, () -> { action.run(); return null; });
    }
}
