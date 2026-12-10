package com.itlzy.aiinterview.infrastructure.file;

/** 简历文本持久化和模型使用前的统一脱敏规则。 */
public final class ResumeTextSanitizer {

    private ResumeTextSanitizer() {
    }

    /** 替换常见联系方式和明确标注的个人身份字段，保留页码等来源标记。 */
    public static String sanitize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String sanitized = text.replaceAll("\\[PAGE (\\d+)\\]", "{{PAGE_$1}}");
        sanitized = sanitized.replaceAll("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", "[邮箱已脱敏]");
        sanitized = sanitized.replaceAll("(?<!\\d)(?:\\+?86[-.\\s]*)?1[3-9]\\d[-.\\s]?\\d{4}[-.\\s]?\\d{4}(?!\\d)", "[手机已脱敏]");
        sanitized = sanitized.replaceAll("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)", "[证件已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(电话|手机|tel|mobile)[:：]\\s*[\\d+\\-.\\s]{8,24}", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(email|e-mail|邮箱|微信|wechat|qq)[:：]\\s*\\S+", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(姓名|name)[:：]\\s*[\\u4e00-\\u9fa5]{2,4}", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(年龄|age)[:：]\\s*\\d{1,2}", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(性别|gender|sex)[:：]\\s*(男|女|male|female)", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(民族|ethnicity)[:：]\\s*[\\u4e00-\\u9fa5]{2,6}", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("(?i)(地址|address|住址)[:：]\\s*[^，。\\n]{5,50}", "$1:[已脱敏]");
        sanitized = sanitized.replaceAll("\\[已脱敏]\\s*\\d{5,12}", "[已脱敏]");
        sanitized = sanitized.replaceAll("(?<!\\d)\\d{6,12}(?!\\d)", "[号码已脱敏]");
        return sanitized.replaceAll("\\{\\{PAGE_(\\d+)\\}\\}", "[PAGE $1]");
    }
}
