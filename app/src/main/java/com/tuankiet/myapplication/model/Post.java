package com.tuankiet.myapplication.model;

import java.io.Serializable;

public class Post implements Serializable {
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_PUBLISHING = "PUBLISHING";
    public static final String STATUS_HANDED_OFF = "HANDED_OFF";
    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_PENDING = "PENDING_QUEUE";

    private long id;
    private String topic;
    private String tone;
    private String language = "Tiếng Việt";
    private String goal = "Tăng tương tác";
    private String targetAudience = "Dân IT / Tech";
    private String contentFacebook;
    private String contentThreads;
    private String contentLinkedIn;
    private String status;
    private boolean targetFacebook;
    private boolean targetThreads;
    private boolean targetLinkedIn;
    private long createdAt;
    private String imageUrl;
    private String imagePrompt;
    private java.util.List<WebImageOption> imageOptions = new java.util.ArrayList<>();

    public java.util.List<WebImageOption> getImageOptions() {
        if (imageOptions == null) imageOptions = new java.util.ArrayList<>();
        return imageOptions;
    }
    public void setImageOptions(java.util.List<? extends WebImageOption> options) {
        imageOptions = options == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(options);
    }
    public WebImageOption getSelectedWebImage() {
        for (WebImageOption image : getImageOptions())
            if (image != null && image.localUri != null && image.localUri.equals(imageUrl)) return image;
        return null;
    }
    public String getImageOptionsJson() { return new com.google.gson.Gson().toJson(getImageOptions()); }
    public void setImageOptionsJson(String json) {
        try {
            WebImageOption[] options = new com.google.gson.Gson().fromJson(json, WebImageOption[].class);
            setImageOptions(options == null ? null : java.util.Arrays.asList(options));
        } catch (RuntimeException e) { setImageOptions(null); }
    }
    private int reachCount;
    private int likeCount;
    private int commentCount;
    private int shareCount;
    private boolean isPublishedFacebook;
    private boolean isPublishedThreads;
    private boolean isPublishedLinkedIn;
    private boolean userApproved;
    private int imageVariantIndex;
    private String idempotencyKey;
    private String fbPostUrl;
    private String threadsPostUrl;
    private String fbPostId;
    private String threadsPostId;
    private String publishError;
    private int retryCount;
    private String fbChannelStatus;
    private String threadsChannelStatus;
    private String fbError;
    private String threadsError;

    public Post() {
        this.status = STATUS_DRAFT;
        this.createdAt = System.currentTimeMillis();
        this.userApproved = false;
        this.imageVariantIndex = 0;
    }

    public Post(long id, String topic, String tone, String contentFacebook, String contentLinkedIn,
                String status, boolean targetFacebook, boolean targetLinkedIn, long createdAt,
                String imageUrl, int reachCount, int likeCount, int commentCount, int shareCount) {
        this.id = id;
        this.topic = topic;
        this.tone = tone;
        this.contentFacebook = contentFacebook;
        this.contentLinkedIn = contentLinkedIn;
        this.status = status;
        this.targetFacebook = targetFacebook;
        this.targetLinkedIn = targetLinkedIn;
        this.createdAt = createdAt;
        this.imageUrl = imageUrl;
        this.reachCount = reachCount;
        this.likeCount = likeCount;
        this.commentCount = commentCount;
        this.shareCount = shareCount;
        this.isPublishedFacebook = targetFacebook && STATUS_PUBLISHED.equals(status);
        this.isPublishedLinkedIn = targetLinkedIn && STATUS_PUBLISHED.equals(status);
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getTone() {
        return tone;
    }

    public void setTone(String tone) {
        this.tone = tone;
    }

    public String getLanguage() {
        return language != null ? language : "Tiếng Việt";
    }

    public String getGoal() {
        return goal != null && !goal.trim().isEmpty() ? goal : "Tăng tương tác";
    }

    public void setGoal(String goal) {
        this.goal = goal;
    }

    public String getTargetAudience() {
        return targetAudience != null && !targetAudience.trim().isEmpty() ? targetAudience : "Dân IT / Tech";
    }

    public void setTargetAudience(String targetAudience) {
        this.targetAudience = targetAudience;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getContentFacebook() {
        return contentFacebook != null ? contentFacebook : "";
    }

    public void setContentFacebook(String contentFacebook) {
        this.contentFacebook = contentFacebook;
    }

    public String getContentThreads() {
        return contentThreads != null ? contentThreads : "";
    }

    public void setContentThreads(String contentThreads) {
        this.contentThreads = contentThreads;
    }

    public String getContentLinkedIn() {
        return contentLinkedIn != null ? contentLinkedIn : "";
    }

    public void setContentLinkedIn(String contentLinkedIn) {
        this.contentLinkedIn = contentLinkedIn;
    }

    public String getStatus() {
        return status != null ? status : STATUS_DRAFT;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isTargetFacebook() {
        return targetFacebook;
    }

    public void setTargetFacebook(boolean targetFacebook) {
        this.targetFacebook = targetFacebook;
    }

    public boolean isTargetThreads() {
        return targetThreads;
    }

    public void setTargetThreads(boolean targetThreads) {
        this.targetThreads = targetThreads;
    }

    public boolean isTargetLinkedIn() {
        return targetLinkedIn;
    }

    public void setTargetLinkedIn(boolean targetLinkedIn) {
        this.targetLinkedIn = targetLinkedIn;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String imageUrl) {
        this.imageUrl = imageUrl;
    }

    public String getImagePrompt() {
        return imagePrompt;
    }

    public void setImagePrompt(String imagePrompt) {
        this.imagePrompt = imagePrompt;
    }

    public int getReachCount() {
        return reachCount;
    }

    public void setReachCount(int reachCount) {
        this.reachCount = reachCount;
    }

    public int getLikeCount() {
        return likeCount;
    }

    public void setLikeCount(int likeCount) {
        this.likeCount = likeCount;
    }

    public int getCommentCount() {
        return commentCount;
    }

    public void setCommentCount(int commentCount) {
        this.commentCount = commentCount;
    }

    public int getShareCount() {
        return shareCount;
    }

    public void setShareCount(int shareCount) {
        this.shareCount = shareCount;
    }

    public boolean isPublishedFacebook() {
        return isPublishedFacebook;
    }

    public void setPublishedFacebook(boolean publishedFacebook) {
        isPublishedFacebook = publishedFacebook;
    }

    public boolean isPublishedThreads() {
        return isPublishedThreads;
    }

    public void setPublishedThreads(boolean publishedThreads) {
        isPublishedThreads = publishedThreads;
    }

    public boolean isPublishedLinkedIn() {
        return isPublishedLinkedIn;
    }

    public void setPublishedLinkedIn(boolean publishedLinkedIn) {
        this.isPublishedLinkedIn = publishedLinkedIn;
    }

    public String getFbPostId() {
        return fbPostId;
    }

    public void setFbPostId(String fbPostId) {
        this.fbPostId = fbPostId;
    }

    public String getThreadsPostId() {
        return threadsPostId;
    }

    public void setThreadsPostId(String threadsPostId) {
        this.threadsPostId = threadsPostId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getFbPostUrl() {
        return fbPostUrl;
    }

    public void setFbPostUrl(String fbPostUrl) {
        this.fbPostUrl = fbPostUrl;
    }

    public String getThreadsPostUrl() {
        return threadsPostUrl;
    }

    public void setThreadsPostUrl(String threadsPostUrl) {
        this.threadsPostUrl = threadsPostUrl;
    }

    public String getPublishError() {
        return publishError;
    }

    public void setPublishError(String publishError) {
        this.publishError = publishError;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public boolean isUserApproved() {
        return userApproved;
    }

    public void setUserApproved(boolean userApproved) {
        this.userApproved = userApproved;
    }

    public int getImageVariantIndex() {
        return imageVariantIndex;
    }

    public void setImageVariantIndex(int imageVariantIndex) {
        this.imageVariantIndex = imageVariantIndex;
    }

    public String getFbChannelStatus() {
        if (fbChannelStatus != null && !fbChannelStatus.trim().isEmpty()) {
            return fbChannelStatus;
        }
        if (isPublishedFacebook) return STATUS_PUBLISHED;
        return getStatus();
    }

    public void setFbChannelStatus(String fbChannelStatus) {
        this.fbChannelStatus = fbChannelStatus;
    }

    public String getThreadsChannelStatus() {
        if (threadsChannelStatus != null && !threadsChannelStatus.trim().isEmpty()) {
            return threadsChannelStatus;
        }
        if (isPublishedThreads) return STATUS_PUBLISHED;
        return getStatus();
    }

    public void setThreadsChannelStatus(String threadsChannelStatus) {
        this.threadsChannelStatus = threadsChannelStatus;
    }

    public String getFbError() {
        return fbError;
    }

    public void setFbError(String fbError) {
        this.fbError = fbError;
    }

    public String getThreadsError() {
        return threadsError;
    }

    public void setThreadsError(String threadsError) {
        this.threadsError = threadsError;
    }
}

