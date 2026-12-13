package com.tuankiet.myapplication.data;

import com.tuankiet.myapplication.agent.CommentSafetyPolicy;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.ui.inbox.InboxFragment;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DatabaseHelperAndInboxSafetyTest {

    @Test
    public void deletePost_validatesPostIdAndRemovesPostAndChannelMetrics() {
        final Set<Long> postsTable = new HashSet<>();
        final Set<Long> metricsTable = new HashSet<>();
        postsTable.add(42L);
        metricsTable.add(42L);

        DatabaseHelper.PostTableGateway fakeGateway = new DatabaseHelper.PostTableGateway() {
            @Override
            public int deleteMetricsByPostId(long postId) {
                return metricsTable.remove(postId) ? 1 : 0;
            }

            @Override
            public int deletePostById(long postId) {
                return postsTable.remove(postId) ? 1 : 0;
            }
        };

        // Invalid IDs must return false without touching tables
        assertFalse(DatabaseHelper.deletePostWithGateway(null, fakeGateway));
        assertFalse(DatabaseHelper.deletePostWithGateway("", fakeGateway));
        assertFalse(DatabaseHelper.deletePostWithGateway("   ", fakeGateway));
        assertFalse(DatabaseHelper.deletePostWithGateway("0", fakeGateway));
        assertFalse(DatabaseHelper.deletePostWithGateway("-7", fakeGateway));
        assertFalse(DatabaseHelper.deletePostWithGateway("not-a-number", fakeGateway));
        assertTrue(postsTable.contains(42L));
        assertTrue(metricsTable.contains(42L));

        // Valid ID deletes both post and its channel metrics
        assertTrue(DatabaseHelper.deletePostWithGateway(" 42 ", fakeGateway));
        assertFalse(postsTable.contains(42L));
        assertFalse(metricsTable.contains(42L));

        // Deleting already-deleted ID returns false
        assertFalse(DatabaseHelper.deletePostWithGateway("42", fakeGateway));
    }

    @Test
    public void selectPostContentForContext_readsContentThreadsProperly() {
        // Threads-only post (content_fb empty) returns content_threads
        assertEquals(
                "Nội dung bài đăng Threads ngắn gọn",
                DatabaseHelper.selectPostContentForContext(
                        "5 Xu Hướng AI",
                        null,
                        "",
                        "Nội dung bài đăng Threads ngắn gọn",
                        ""
                )
        );

        // Dual-channel post prefers content_threads when platform is THREADS or title has [Threads]
        assertEquals(
                "Bản Threads <= 500",
                DatabaseHelper.selectPostContentForContext(
                        "5 Xu Hướng AI",
                        SocialPlatform.THREADS,
                        "Bản Facebook dài",
                        "Bản Threads <= 500",
                        ""
                )
        );
        assertEquals(
                "Bản Threads <= 500",
                DatabaseHelper.selectPostContentForContext(
                        "[Threads] 5 Xu Hướng AI",
                        null,
                        "Bản Facebook dài",
                        "Bản Threads <= 500",
                        ""
                )
        );

        // Facebook context prefers content_fb
        assertEquals(
                "Bản Facebook dài",
                DatabaseHelper.selectPostContentForContext(
                        "5 Xu Hướng AI",
                        SocialPlatform.FACEBOOK,
                        "Bản Facebook dài",
                        "Bản Threads <= 500",
                        ""
                )
        );

        assertNull(DatabaseHelper.selectPostContentForContext("Chủ đề", null, "  ", null, ""));
    }

    @Test
    public void canSendLiveCommentReply_preventsFakeAutoReplyWhenTokenMissing() {
        assertFalse(InboxFragment.canSendLiveCommentReply("1789001", SocialPlatform.THREADS, null, "fb_token"));
        assertFalse(InboxFragment.canSendLiveCommentReply("1789001", SocialPlatform.THREADS, "   ", "fb_token"));
        assertFalse(InboxFragment.canSendLiveCommentReply("998877_11", SocialPlatform.FACEBOOK, "th_token", ""));
        assertFalse(InboxFragment.canSendLiveCommentReply(null, SocialPlatform.THREADS, "th_token", "fb_token"));

        assertTrue(InboxFragment.canSendLiveCommentReply("1789001", SocialPlatform.THREADS, "th_valid_token", null));
        assertTrue(InboxFragment.canSendLiveCommentReply("998877_11", SocialPlatform.FACEBOOK, null, "fb_valid_token"));
    }

    @Test
    public void classifyAutoReplyBlockBucket_mapsEachReasonCodeAccurately() {
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.NEGATIVE,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_NEGATIVE)
        );
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.SPAM,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_SPAM)
        );
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.PII,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_PII)
        );
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.LOW_CONFIDENCE,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_LOW_CONFIDENCE)
        );
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.SUGGESTION_OR_COMPLEX,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_SUGGESTION)
        );
        assertEquals(
                InboxFragment.AutoReplyBlockBucket.SUGGESTION_OR_COMPLEX,
                InboxFragment.classifyAutoReplyBlockBucket(CommentSafetyPolicy.CODE_BLOCKED_NON_FAQ)
        );
    }

    @Test
    public void hasUnsavedReplyDraft_detectsUserTypedOrModifiedDraftOnly() {
        // Untouched auto-prefill -> not unsaved user draft
        assertFalse(InboxFragment.hasUnsavedReplyDraft(true, "Cảm ơn bạn!", "Cảm ơn bạn!"));
        // Empty input -> nothing to lose
        assertFalse(InboxFragment.hasUnsavedReplyDraft(true, "", "   "));
        // Hidden input (read-only answered state) -> false
        assertFalse(InboxFragment.hasUnsavedReplyDraft(false, "", "Nội dung"));

        // User typed into empty reply box -> unsaved draft!
        assertTrue(InboxFragment.hasUnsavedReplyDraft(true, "", "Chào bạn, mình đang kiểm tra..."));
        // User modified auto-prefilled suggestion -> unsaved draft!
        assertTrue(InboxFragment.hasUnsavedReplyDraft(true, "Cảm ơn bạn!", "Cảm ơn bạn Minh rất nhiều!"));
    }
}
