package com.itlzy.aiinterview.modules.ai.converter;

import com.itlzy.aiinterview.modules.ai.vo.ResumeAnalysisReportSchema;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.converter.StructuredOutputConverter;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 合同12：简历分析输出清洗器——与 LenientReportConverter 同形，只换 schema。 */
public class LenientResumeAnalysisConverter implements StructuredOutputConverter<ResumeAnalysisReportSchema> {

    private static final Pattern FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```");

    private final BeanOutputConverter<ResumeAnalysisReportSchema> delegate =
            new BeanOutputConverter<>(ResumeAnalysisReportSchema.class);

    @Override
    public String getFormat() {
        return delegate.getFormat();
    }

    @Override
    public ResumeAnalysisReportSchema convert(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("模型输出为空");
        }
        Matcher fence = FENCE.matcher(source);
        String json = fence.find() ? fence.group(1).trim() : extractBraces(source.trim());
        return delegate.convert(json);
    }

    private String extractBraces(String s) {
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        return (start >= 0 && end > start) ? s.substring(start, end + 1) : s;
    }
}
