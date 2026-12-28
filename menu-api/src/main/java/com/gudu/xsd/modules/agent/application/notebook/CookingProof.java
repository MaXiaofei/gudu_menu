package com.gudu.xsd.modules.agent.application.notebook;

/** 仅接受可信来源提供的、与本人当前草稿版本一致的做菜凭据。 */
final class CookingProof {
    private CookingProof() {}

    record Evidence(String id, long family, long account, long profile, long draft, long version, boolean valid) {}

    @FunctionalInterface
    interface Source {
        Evidence find(String id);
    }

    static void verify(Source source, String id, long family, long account, long profile, long draft, long version) {
        if (source == null || id == null || !id.matches("[a-z0-9_-]{1,64}")
                || family <= 0 || account <= 0 || profile <= 0 || draft <= 0 || version <= 0) {
            throw rejected();
        }
        Evidence evidence;
        try {
            evidence = source.find(id);
        } catch (RuntimeException unavailable) {
            throw rejected();
        }
        if (!new Evidence(id, family, account, profile, draft, version, true).equals(evidence)) {
            throw rejected();
        }
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException("无法核实做菜凭据");
    }
}
