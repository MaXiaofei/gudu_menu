package com.gudu.xsd.modules.agent.application.notebook;

/** 调用方已核实当前家庭、成员身份和记录版本。 */
final class FamilyRules {
    private FamilyRules() {}

    static String propose(String text, boolean separateCopyConfirmed) {
        if (!separateCopyConfirmed) {
            throw new IllegalArgumentException("请确认家庭提议是独立副本，删除个人偏好不会撤回该提议");
        }
        String content = text == null ? "" : text.strip();
        if (content.isEmpty() || content.codePointCount(0, content.length()) > 100) {
            throw new IllegalArgumentException("家庭偏好须为 1 至 100 字");
        }
        return content;
    }

    static String decide(String state, boolean owner, boolean approve) {
        if (!owner || !"PENDING".equals(state)) {
            throw new IllegalArgumentException("无法审批该家庭提议");
        }
        return approve ? "ACTIVE" : "DELETED";
    }

    static boolean visible(String state, boolean author, boolean owner, boolean forUse) {
        return "ACTIVE".equals(state) || (!forUse && "PENDING".equals(state) && (author || owner));
    }

    static void requireWithdrawal(boolean author, boolean owner) {
        if (!author && !owner) {
            throw new IllegalArgumentException("无法撤回该家庭偏好");
        }
    }
}
