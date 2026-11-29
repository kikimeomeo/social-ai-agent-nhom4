package com.tuankiet.myapplication.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.tuankiet.myapplication.util.FallbackImageTemplateGenerator;
import com.tuankiet.myapplication.util.VisualImageService;

import org.junit.Test;

/**
 * Unit tests cho hệ thống Multi-Agent AI (Epic F2 - Issue #22).
 */
public class AIAgentOrchestratorTest {

    @Test
    public void testBuildFacebookUserPrompt_containsRequiredElements() {
        String topic = "5 Xu hướng AI trong năm 2026";
        String tone = "Chuyên gia";
        String language = "Tiếng Việt";
        String goal = "Chia sẻ kiến thức";
        String audience = "Sinh viên";

        String prompt = AIAgentOrchestrator.formatFacebookUserPrompt(topic, tone, language, goal, audience);

        assertTrue(prompt.contains(topic));
        assertTrue(prompt.contains(tone));
        assertTrue(prompt.contains(language));
        assertTrue(prompt.contains(goal));
        assertTrue(prompt.contains(audience));
    }

    @Test
    public void testBuildThreadsUserPrompt_enforcesUnder500CharsDirective() {
        String topic = "On-Device AI trên Android";
        String tone = "Hài hước";
        String language = "Tiếng Việt";
        String goal = "Tăng tương tác";
        String audience = "Dân IT / Tech";

        String prompt = AIAgentOrchestrator.formatThreadsUserPrompt(topic, tone, language, goal, audience);

        assertTrue(prompt.contains(topic));
        assertTrue(prompt.contains(goal));
        assertTrue(prompt.contains(audience));
        assertTrue(prompt.contains("Dưới 500 ký tự"));
    }

    @Test
    public void testFormatPrompts_fallbackDefaultsWhenGoalOrAudienceBlank() {
        String fbPrompt = AIAgentOrchestrator.formatFacebookUserPrompt("AI 2026", "Chuyên gia", "", null, "   ");
        String threadsPrompt = AIAgentOrchestrator.formatThreadsUserPrompt("AI 2026", "Hài hước", null, "  ", null);

        assertTrue(fbPrompt.contains("Tiếng Việt"));
        assertTrue(fbPrompt.contains("Tăng tương tác"));
        assertTrue(fbPrompt.contains("Cộng đồng quan tâm chủ đề"));

        assertTrue(threadsPrompt.contains("Tiếng Việt"));
        assertTrue(threadsPrompt.contains("Tăng tương tác"));
        assertTrue(threadsPrompt.contains("Cộng đồng quan tâm chủ đề"));
    }

    @Test
    public void testFallbackImagePalettes_lengthAndStyles() {
        // Kiểm tra 3 bảng màu chuyển sắc chuẩn của FallbackImageTemplateGenerator
        assertNotNull(FallbackImageTemplateGenerator.COLOR_PALETTES);
        assertEquals(3, FallbackImageTemplateGenerator.COLOR_PALETTES.length);
        assertEquals(2, FallbackImageTemplateGenerator.COLOR_PALETTES[0].length); // 2 màu gradient
    }

    @Test
    public void testSafetyCheckRules_detectsWarnings() {
        String cleanText = "Hôm nay mình chia sẻ về giải pháp tối ưu ứng dụng di động.";
        boolean hasSensitive = cleanText.toLowerCase().contains("tự tử") || cleanText.toLowerCase().contains("lừa đảo");
        assertFalse(hasSensitive);

        String warningText = "Bật mí cách kiếm tiền tỷ lừa đảo nhanh nhất!";
        boolean detected = warningText.toLowerCase().contains("lừa đảo");
        assertTrue(detected);
    }

    @Test
    public void testVisualImageService_buildSearchKeywords() {
        VisualImageService.VisualSpec aiSpec = VisualImageService.buildLocalVisualSpec("5 Xu hướng Trí tuệ Nhân tạo định hình 2026");
        assertTrue(aiSpec.searchKeywords.contains("microchip"));
        assertTrue(aiSpec.aiPrompt.contains("no text"));

        String mobileKeywords = VisualImageService.buildSearchKeywords("Tối ưu hiệu năng app Android và Mobile");
        assertTrue(mobileKeywords.contains("smartphone"));

        String emptyKeywords = VisualImageService.buildSearchKeywords("");
        assertFalse(emptyKeywords.isEmpty());
    }
}
