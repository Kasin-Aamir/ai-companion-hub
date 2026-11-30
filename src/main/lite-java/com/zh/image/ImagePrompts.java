package com.zh.image;

/**
 * 【lite 桩】生图提示词组装阉割版（分层构建，PLAN 部署 §产品矩阵）。
 * <p>
 * 幽幽的形象提示词（IDENTITY/OUTFIT/表情映射/节日装扮等）是商业资产，
 * 只存在于 full 构建。此桩仅保持 {@code MessageHandler} 引用到的三个
 * 静态方法签名不变，返回空串（配合 {@link ImageGenClient} 桩恒返回 null，
 * 提示词内容不会被真正使用）。
 */
public final class ImagePrompts {

    private ImagePrompts() {
    }

    public static String composeSelfie(String sceneTags) {
        return "";
    }

    public static String composeSelfie(String sceneTags, String emotion) {
        return "";
    }

    public static String composeSelfie3D(String sceneTags, String emotion) {
        return "";
    }

    public static String negativeFor(String templateName) {
        return "";
    }

    public static String composeMeme(String expressionTags) {
        return "";
    }

    public static String sanitize(String raw) {
        return raw == null ? "" : raw;
    }
}
