package com.exteragram.messenger.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.exteragram.messenger.ai.data.Provider;
import com.exteragram.messenger.ai.data.Service;
import com.exteragram.messenger.ai.network.ReasoningFilter;

import org.junit.Test;

public class AiParityTest {

    private static String run(String... chunks) {
        ReasoningFilter f = new ReasoningFilter();
        StringBuilder out = new StringBuilder();
        for (String c : chunks) {
            out.append(f.filter(c));
        }
        out.append(f.flush());
        return out.toString();
    }

    @Test
    public void plainTextPassesThrough() {
        assertEquals("hello world", run("hello ", "world"));
    }

    @Test
    public void stripsThinkBlocksIncludingUppercase() {
        assertEquals("answer", run("<think>plan</think>answer"));
        assertEquals("answer", run("<THINK>plan</THINK>answer"));
        assertEquals("ab", run("a<think>x</think>b"));
        assertEquals("ac", run("<think>1</think>a<think>2</think>c"));
    }

    @Test
    public void tagSplitAcrossChunks() {
        assertEquals("answer", run("<thi", "nk>plan</th", "ink>answer"));
    }

    @Test
    public void unclosedThinkIsDropped() {
        assertEquals("a", run("a<think>never closed"));
    }

    @Test
    public void reasoningTextAndSignal() {
        ReasoningFilter f = new ReasoningFilter();
        assertEquals("", f.filter("<think>deep thought</think>"));
        assertTrue(f.consumeReasoningSignal());
        assertFalse(f.consumeReasoningSignal());
        assertEquals("deep thought", f.consumeReasoning());
        assertNull(f.consumeReasoning());
    }

    @Test
    public void stripHelper() {
        assertEquals("x", ReasoningFilter.strip("<think>y</think>x"));
        assertEquals("", ReasoningFilter.strip(null));
    }

    @Test
    public void serviceReasoningEffortLegacyAndClamp() {
        Service legacyOn = new Service("u", "m", "k", true);
        assertEquals(Service.REASONING_MEDIUM, legacyOn.getReasoningEffort());
        Service legacyOff = new Service("u", "m", "k", false);
        assertEquals(Service.REASONING_OFF, legacyOff.getReasoningEffort());
        Service s = new Service("u", "m", "k");
        s.setReasoningEffort(Service.REASONING_HIGH);
        assertTrue(s.isReasoningEnabled());
        s.setReasoningEffort(Service.REASONING_OFF);
        assertFalse(s.isReasoningEnabled());
        s.setReasoningEffort(99);
        assertEquals(Service.REASONING_HIGH, s.getReasoningEffort());
        s.setReasoningEffort(-5);
        assertEquals(Service.REASONING_OFF, s.getReasoningEffort());
        s.setReasoningEnabled(true);
        assertEquals(Service.REASONING_MEDIUM, s.getReasoningEffort());
    }

    @Test
    public void providerMatching() {
        Provider p = Provider.matching("https://API.openai.com/v1/");
        assertNotNull(p);
        assertEquals("openai", p.getId());
        assertNull(Provider.matching("https://example.com"));
        assertNull(Provider.matching(null));
        assertNotNull(Provider.matching("https://api.deepseek.com/v1"));
    }
}
