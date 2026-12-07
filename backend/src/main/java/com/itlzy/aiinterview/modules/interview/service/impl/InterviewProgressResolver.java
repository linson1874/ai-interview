package com.itlzy.aiinterview.modules.interview.service.impl;

import com.itlzy.aiinterview.modules.interview.FollowupDecision;
import com.itlzy.aiinterview.modules.interview.FollowupStrategy;
import com.itlzy.aiinterview.modules.interview.entity.InterviewQuestion;
import com.itlzy.aiinterview.modules.interview.vo.InterviewProgressVO;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 合同15：只根据已落库的作答、评分、题序和父子关系派生当前进度。 */
final class InterviewProgressResolver {

    private InterviewProgressResolver() {
    }

    static InterviewProgressVO resolve(List<InterviewQuestion> questions, long maxFollowups) {
        Map<Long, List<InterviewQuestion>> children = new HashMap<>();
        List<InterviewQuestion> roots = questions.stream()
                .filter(question -> question.getParentQuestionId() == null)
                .sorted(Comparator.comparing(InterviewQuestion::getOrderNo,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(InterviewQuestion::getId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        for (InterviewQuestion question : questions) {
            if (question.getParentQuestionId() != null) {
                children.computeIfAbsent(question.getParentQuestionId(), ignored -> new java.util.ArrayList<>())
                        .add(question);
            }
        }
        children.values().forEach(items -> items.sort(Comparator.comparing(InterviewQuestion::getId)));
        long usedFollowups = questions.stream().filter(question -> question.getParentQuestionId() != null).count();

        for (InterviewQuestion root : roots) {
            InterviewQuestion current = root;
            int depth = 0;
            while (current != null) {
                if (current.getScore() == null) {
                    return progress(current.getId(), "ANSWER");
                }

                List<InterviewQuestion> directChildren = children.get(current.getId());
                if (directChildren != null && !directChildren.isEmpty()) {
                    current = directChildren.get(0);
                    depth++;
                    continue;
                }

                FollowupStrategy strategy = FollowupDecision.decide(current.getScore(), depth);
                if (!strategy.isStop() && usedFollowups < maxFollowups) {
                    return progress(current.getId(), "FOLLOWUP_DECISION");
                }
                current = null;
            }
        }
        return progress(null, "COMPLETE");
    }

    private static InterviewProgressVO progress(Long activeQuestionId, String phase) {
        InterviewProgressVO value = new InterviewProgressVO();
        value.setActiveQuestionId(activeQuestionId);
        value.setPhase(phase);
        return value;
    }
}
