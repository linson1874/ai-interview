package com.itlzy.aiinterview.modules.knowledgebase.async;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeDocumentConsumerGuardTest {

    @Test
    void causeContainsWalksWrappedLettuceErrors() {
        RuntimeException nested = new RuntimeException("BUSYGROUP Consumer Group name already exists");
        RuntimeException wrapped = new RuntimeException("Error in execution", nested);
        assertTrue(KnowledgeDocumentConsumer.causeContains(wrapped, "BUSYGROUP"));
        assertTrue(KnowledgeDocumentConsumer.causeContains(wrapped, "Error in execution"));
        assertFalse(KnowledgeDocumentConsumer.causeContains(wrapped, "NOGROUP"));
    }

    @Test
    void causeContainsNullSafe() {
        assertFalse(KnowledgeDocumentConsumer.causeContains(null, "BUSYGROUP"));
        assertTrue(KnowledgeDocumentConsumer.causeContains(new RuntimeException("no such key"), "no such key"));
    }
}
