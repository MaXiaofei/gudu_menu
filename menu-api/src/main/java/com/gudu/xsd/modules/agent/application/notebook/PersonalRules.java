package com.gudu.xsd.modules.agent.application.notebook;

final class PersonalRules {
    private PersonalRules() {}

    static String confirm(String category, String text, boolean confirmed) {
        if (!confirmed) {
            throw new IllegalArgumentException("请先确认保存个人偏好");
        }
        if (!"TASTE".equals(category) && !"LIKE".equals(category) && !"AVOID".equals(category)) {
            throw new IllegalArgumentException("请选择有效的偏好类别");
        }
        String body = text == null ? "" : text.replaceAll("[\\p{Z}\\s]+", " ").strip();
        if (body.isEmpty() || body.codePointCount(0, body.length()) > 100
                || body.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请输入 1 至 100 字的偏好");
        }
        return body;
    }

    static boolean readable(boolean sameProfile, boolean forUse, boolean personalized) {
        return sameProfile && (!forUse || personalized);
    }
}
