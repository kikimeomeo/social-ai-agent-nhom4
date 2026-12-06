package com.tuankiet.myapplication.util;

import org.junit.Test;
import static org.junit.Assert.*;

public class ImageSearchKeywordsTest {
    @Test public void translatesExactInputForFallbackAndRemovesMarker() {
        String outline="1. Nội dung\n[IMAGE_SEARCH_EN: Happy prison]";
        assertEquals("Happy prison",ImageSearchKeywords.fromOutline(outline,"Nhà giam hạnh phúc"));
        assertEquals("1. Nội dung",ImageSearchKeywords.stripMarker(outline));
        assertEquals(java.util.Arrays.asList("Nhà giam hạnh phúc","Happy prison"),
                ImageSearchKeywords.queries("Nhà giam hạnh phúc",ImageSearchKeywords.fromOutline(outline,"Nhà giam hạnh phúc")));
    }
    @Test public void preservesVietnameseTopicWhenMarkerIsMissingOrInvalid() {
        assertEquals("",ImageSearchKeywords.fromOutline("Outline","Cà phê Việt Nam"));
        assertEquals("",ImageSearchKeywords.fromOutline("[IMAGE_SEARCH_EN: ]","Chủ đề"));
        assertEquals("",ImageSearchKeywords.fromTopic(null));
        assertEquals(java.util.Collections.singletonList("Cà phê Việt Nam"),ImageSearchKeywords.queries("Cà phê Việt Nam",""));
    }
    @Test public void primaryQueryIsNotSummarizedTranslatedOrTruncated() {
        String topic="Nhà giam hạnh phúc\n"+new String(new char[180]).replace('\0','x');
        assertEquals(topic,ImageSearchKeywords.queries(topic,"Happy prison").get(0));
        assertEquals(java.util.Collections.singletonList("coffee cup"),ImageSearchKeywords.queries("coffee cup","Coffee cup"));
        assertTrue(ImageSearchKeywords.queries("","unrelated fallback").isEmpty());
    }
}
