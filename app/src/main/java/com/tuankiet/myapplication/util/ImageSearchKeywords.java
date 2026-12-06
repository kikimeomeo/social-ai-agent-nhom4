package com.tuankiet.myapplication.util;

import java.util.regex.*;

/** Keep the user's input as the primary query; translate it only for a fallback. */
public final class ImageSearchKeywords {
    private static final Pattern MARKER=Pattern.compile("\\[IMAGE_SEARCH(?:_EN)?:\\s*([^\\]\\r\\n]{1,4000})\\]",Pattern.CASE_INSENSITIVE);
    public static String fromTopic(String topic) {
        return topic==null?"":topic.trim();
    }
    public static String fromOutline(String outline,String topic) {
        Matcher match=MARKER.matcher(outline==null?"":outline);
        if(!match.find())return "";
        String english=fromTopic(match.group(1));
        return english.equalsIgnoreCase(fromTopic(topic))?"":english;
    }
    public static java.util.List<String> queries(String topic,String english) {
        java.util.List<String> queries=new java.util.ArrayList<>();
        String primary=fromTopic(topic),fallback=fromTopic(english);
        if(!primary.isEmpty())queries.add(primary);
        if(!primary.isEmpty()&&!fallback.isEmpty()&&!fallback.equalsIgnoreCase(primary))queries.add(fallback);
        return queries;
    }
    public static String stripMarker(String outline) { return MARKER.matcher(outline).replaceAll("").trim(); }
}
