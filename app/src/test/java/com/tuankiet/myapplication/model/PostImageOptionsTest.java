package com.tuankiet.myapplication.model;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class PostImageOptionsTest {
    @Test public void sourceAndSelectedFileSurviveJsonRoundTrip() {
        WebImageOption first=new WebImageOption();first.localUri="file:///a.jpg";first.imageUrl="https://example.com/a.jpg";
        WebImageOption second=new WebImageOption();second.localUri="file:///b.jpg";second.sourceUrl="https://example.com/source";
        second.provider="Google Images";
        Post post=new Post();post.setImageOptions(Arrays.asList(first,second));post.setImageUrl(second.localUri);
        Post restored=new Post();restored.setImageOptionsJson(post.getImageOptionsJson());restored.setImageUrl(post.getImageUrl());
        assertEquals(2,restored.getImageOptions().size());
        assertEquals(second.sourceUrl,restored.getSelectedWebImage().sourceUrl);
        restored.setImageUrl("");assertNull(restored.getSelectedWebImage());
    }
    @Test public void legacyAndMalformedDataDoNotCrashDrafts() {
        Post post=new Post();post.setImageOptionsJson(null);assertTrue(post.getImageOptions().isEmpty());
        post.setImageOptionsJson("invalid");assertTrue(post.getImageOptions().isEmpty());
    }
}
