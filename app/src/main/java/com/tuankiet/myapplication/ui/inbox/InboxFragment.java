package com.tuankiet.myapplication.ui.inbox;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.work.Data;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.agent.CommentSafetyPolicy;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.DialogReplyCommentBinding;
import com.tuankiet.myapplication.databinding.FragmentInboxBinding;
import com.tuankiet.myapplication.model.CommentItem;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.util.RealSocialPublisher;
import com.tuankiet.myapplication.worker.CommentSyncWorker;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class InboxFragment extends Fragment {

    private FragmentInboxBinding binding;
    private CommentAdapter adapter;
    private MockDataRepository repository;
    private SecurePreferenceManager prefManager;
    private AIAgentOrchestrator orchestrator;

    private final List<CommentItem> cachedComments = new ArrayList<>();
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private String selectedChannel = InboxFilterHelper.CHANNEL_ALL;
    private String selectedPost = InboxFilterHelper.POST_ALL;
    private String selectedStatus = InboxFilterHelper.STATUS_ALL;
    private long pendingOpenCommentId = -1L;
    private boolean isBotRunning = false;
    private boolean requestedNotificationPermInInbox = false;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentInboxBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        repository = MockDataRepository.getInstance(requireContext());
        prefManager = SecurePreferenceManager.getInstance(requireContext());
        orchestrator = new AIAgentOrchestrator(requireContext());

        // Xin quyền runtime POST_NOTIFICATIONS (Android 13+) khi người dùng mở Tab Inbox nếu chưa cấp
        if (!requestedNotificationPermInInbox
                && !com.tuankiet.myapplication.util.NotificationHelper.hasNotificationPermission(requireContext())) {
            requestedNotificationPermInInbox = true;
            com.tuankiet.myapplication.util.NotificationHelper.requestNotificationPermissionIfNeeded(requireActivity());
        }

        // Đảm bảo đồng bộ nền định kỳ bằng WorkManager luôn được đăng ký
        CommentSyncWorker.schedulePeriodicSync(requireContext());

        setupRecyclerView();
        setupFilters();
        setupSwipeRefresh();
        setupAutoReplyControls();
        loadComments();
        updateSyncStatusLabel();
        openPendingCommentIfNeeded();
    }

    public void openCommentByIdWhenReady(long commentId) {
        this.pendingOpenCommentId = commentId;
        if (binding != null && isAdded()) {
            loadComments();
            openPendingCommentIfNeeded();
        }
    }

    private void openPendingCommentIfNeeded() {
        if (pendingOpenCommentId <= 0 || binding == null || !isAdded()) {
            return;
        }
        final long targetId = pendingOpenCommentId;
        pendingOpenCommentId = -1L;
        CommentItem target = repository.getCommentById(targetId);
        if (target != null) {
            if (!InboxFilterHelper.CHANNEL_ALL.equals(selectedChannel)
                    || !InboxFilterHelper.POST_ALL.equals(selectedPost)
                    || !InboxFilterHelper.STATUS_ALL.equals(selectedStatus)) {
                selectedChannel = InboxFilterHelper.CHANNEL_ALL;
                selectedPost = InboxFilterHelper.POST_ALL;
                selectedStatus = InboxFilterHelper.STATUS_ALL;
                applyAllFilters();
            }
            binding.rvComments.post(() -> {
                if (binding != null && isAdded()) {
                    openReplyBottomSheet(target);
                }
            });
        }
    }

    private void setupRecyclerView() {
        adapter = new CommentAdapter();
        binding.rvComments.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.rvComments.setAdapter(adapter);
        adapter.setOnCommentClickListener(this::openReplyBottomSheet);
    }

    private void setupFilters() {
        // 1. Channel Filter
        binding.tabFilterAll.setOnClickListener(v -> selectChannelFilter(InboxFilterHelper.CHANNEL_ALL));
        binding.tabFilterFacebook.setOnClickListener(v -> selectChannelFilter(InboxFilterHelper.CHANNEL_FACEBOOK));
        binding.tabFilterThreads.setOnClickListener(v -> selectChannelFilter(InboxFilterHelper.CHANNEL_THREADS));

        // 2. Status Filter
        binding.tabStatusAll.setOnClickListener(v -> selectStatusFilter(InboxFilterHelper.STATUS_ALL));
        binding.tabStatusUnanswered.setOnClickListener(v -> selectStatusFilter(InboxFilterHelper.STATUS_UNANSWERED));
        binding.tabStatusAnswered.setOnClickListener(v -> selectStatusFilter(InboxFilterHelper.STATUS_ANSWERED));

        // 3. Post Filter Picker + Clear
        binding.layoutPostFilter.setOnClickListener(v -> showPostFilterDialog());
        binding.tvClearPostFilter.setOnClickListener(v -> {
            selectedPost = InboxFilterHelper.POST_ALL;
            applyAllFilters();
        });

        // Reset all filters
        View.OnClickListener resetAction = v -> {
            selectedChannel = InboxFilterHelper.CHANNEL_ALL;
            selectedPost = InboxFilterHelper.POST_ALL;
            selectedStatus = InboxFilterHelper.STATUS_ALL;
            applyAllFilters();
        };
        binding.tvResetFilters.setOnClickListener(resetAction);
        binding.btnEmptyResetFilters.setOnClickListener(resetAction);
    }

    private void selectChannelFilter(String channel) {
        selectedChannel = channel;
        // Nếu bài viết đang chọn không tồn tại trong kênh mới, tự reset về "Tất cả bài viết"
        if (!InboxFilterHelper.POST_ALL.equals(selectedPost)) {
            List<String> validPosts = InboxFilterHelper.extractDistinctPosts(cachedComments, selectedChannel);
            if (!validPosts.contains(selectedPost)) {
                selectedPost = InboxFilterHelper.POST_ALL;
            }
        }
        applyAllFilters();
    }

    private void selectStatusFilter(String status) {
        selectedStatus = status;
        applyAllFilters();
    }

    private void showPostFilterDialog() {
        List<String> distinctPosts = InboxFilterHelper.extractDistinctPosts(cachedComments, selectedChannel);
        List<String> options = new ArrayList<>();
        options.add(getString(com.tuankiet.myapplication.R.string.filter_post_all));
        options.addAll(distinctPosts);

        int checkedIndex = 0;
        if (!InboxFilterHelper.POST_ALL.equals(selectedPost)) {
            for (int i = 1; i < options.size(); i++) {
                if (options.get(i).equalsIgnoreCase(selectedPost)) {
                    checkedIndex = i;
                    break;
                }
            }
        }

        CharSequence[] items = options.toArray(new CharSequence[0]);
        new AlertDialog.Builder(requireContext())
                .setTitle(getString(com.tuankiet.myapplication.R.string.message_filter_comments_by_post))
                .setSingleChoiceItems(items, checkedIndex, (dialog, which) -> {
                    selectedPost = (which == 0) ? InboxFilterHelper.POST_ALL : options.get(which);
                    applyAllFilters();
                    dialog.dismiss();
                })
                .setNegativeButton(getString(com.tuankiet.myapplication.R.string.ui_close), null)
                .show();
    }

    private void applyAllFilters() {
        if (binding == null) return;

        adapter.applyFilters(selectedChannel, selectedPost, selectedStatus);

        // Update Channel Pill visuals
        int activeColor = getResources().getColor(R.color.primary);
        int textInactive = getResources().getColor(R.color.text_muted);
        applyFilterPill(binding.tabFilterAll, InboxFilterHelper.CHANNEL_ALL.equals(selectedChannel), activeColor, Color.WHITE, textInactive);
        applyFilterPill(binding.tabFilterFacebook, InboxFilterHelper.CHANNEL_FACEBOOK.equals(selectedChannel), activeColor, Color.WHITE, textInactive);
        applyFilterPill(binding.tabFilterThreads, InboxFilterHelper.CHANNEL_THREADS.equals(selectedChannel), activeColor, Color.WHITE, textInactive);

        // Update Status Pill visuals + live counts
        int[] statusCounts = InboxFilterHelper.countByStatus(cachedComments, selectedChannel, selectedPost);
        binding.tabStatusAll.setText(getString(com.tuankiet.myapplication.R.string.message_all) + statusCounts[0] + ")");
        binding.tabStatusUnanswered.setText(getString(com.tuankiet.myapplication.R.string.message_unanswered) + statusCounts[1] + ")");
        binding.tabStatusAnswered.setText(getString(com.tuankiet.myapplication.R.string.message_answered) + statusCounts[2] + ")");

        int cardBg = getResources().getColor(R.color.card_bg);
        int primaryDark = getResources().getColor(R.color.primary_dark);
        applyFilterPill(binding.tabStatusAll, InboxFilterHelper.STATUS_ALL.equals(selectedStatus), cardBg, primaryDark, textInactive);
        applyFilterPill(binding.tabStatusUnanswered, InboxFilterHelper.STATUS_UNANSWERED.equals(selectedStatus), cardBg, primaryDark, textInactive);
        applyFilterPill(binding.tabStatusAnswered, InboxFilterHelper.STATUS_ANSWERED.equals(selectedStatus), cardBg, primaryDark, textInactive);

        // Update Post Filter Pill label
        boolean isSpecificPost = !InboxFilterHelper.POST_ALL.equals(selectedPost);
        binding.tvSelectedPostFilter.setText(isSpecificPost ? selectedPost : getString(com.tuankiet.myapplication.R.string.filter_post_all));
        binding.tvClearPostFilter.setVisibility(isSpecificPost ? View.VISIBLE : View.GONE);

        // Summary + Reset link + Empty State
        int shown = adapter.getFilteredCount();
        int riskCount = adapter.getRiskAlertCountInDisplayed();
        String summaryText = getString(com.tuankiet.myapplication.R.string.message_showing) + shown + getString(com.tuankiet.myapplication.R.string.message_comments);
        if (riskCount > 0) {
            summaryText += " • " + riskCount + getString(com.tuankiet.myapplication.R.string.message_safety_alerts);
        }
        binding.tvFilterSummary.setText(summaryText);

        boolean hasActiveFilter = !InboxFilterHelper.CHANNEL_ALL.equals(selectedChannel)
                || isSpecificPost
                || !InboxFilterHelper.STATUS_ALL.equals(selectedStatus);
        binding.tvResetFilters.setVisibility(hasActiveFilter ? View.VISIBLE : View.GONE);

        binding.rvComments.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
        binding.layoutEmptyComments.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
    }

    private void applyFilterPill(TextView tab, boolean active, int activeBgColor, int activeTextColor, int inactiveTextColor) {
        if (active) {
            tab.setBackgroundResource(R.drawable.bg_soft_pill);
            tab.setBackgroundTintList(ColorStateList.valueOf(activeBgColor));
            tab.setTextColor(activeTextColor);
        } else {
            tab.setBackground(null);
            tab.setBackgroundTintList(null);
            tab.setTextColor(inactiveTextColor);
        }
    }

    private void setupSwipeRefresh() {
        binding.swipeRefreshLayout.setColorSchemeColors(
                getResources().getColor(R.color.primary),
                getResources().getColor(R.color.status_blue)
        );

        binding.swipeRefreshLayout.setOnRefreshListener(this::triggerManualCommentSync);
        binding.tvRefreshInbox.setOnClickListener(v -> {
            if (binding != null && !binding.swipeRefreshLayout.isRefreshing()) {
                binding.swipeRefreshLayout.setRefreshing(true);
                triggerManualCommentSync();
            }
        });
    }

    /**
     * Kéo để làm mới (Pull-to-refresh) kích hoạt trực tiếp CommentSyncWorker (WorkManager)
     * và lắng nghe trạng thái hoàn tất để cập nhật Inbox + thời gian đồng bộ.
     */
    private void triggerManualCommentSync() {
        if (!isAdded() || binding == null) return;

        UUID workId = CommentSyncWorker.enqueueImmediateSync(requireContext());
        final boolean[] handled = {false};
        WorkManager.getInstance(requireContext())
                .getWorkInfoByIdLiveData(workId)
                .observe(getViewLifecycleOwner(), workInfo -> {
                    if (handled[0] || workInfo == null || binding == null) return;
                    WorkInfo.State state = workInfo.getState();
                    if (state.isFinished()) {
                        handled[0] = true;
                        binding.swipeRefreshLayout.setRefreshing(false);
                        loadComments();
                        updateSyncStatusLabel();

                        Data output = workInfo.getOutputData();
                        String msg = output.getString(CommentSyncWorker.KEY_STATUS_MESSAGE);
                        if (msg == null || msg.trim().isEmpty()) {
                            msg = (state == WorkInfo.State.SUCCEEDED)
                                    ? getString(com.tuankiet.myapplication.R.string.message_comments_synced)
                                    : getString(com.tuankiet.myapplication.R.string.message_comment_sync_incomplete_please_try_again);
                        }
                        if (getContext() != null) {
                            Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        }
                    }
                });
    }

    private void updateSyncStatusLabel() {
        if (binding == null) return;
        long lastSync = prefManager.getLastCommentSyncTime();
        if (lastSync > 0L) {
            String timeStr = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(lastSync));
            binding.tvSyncStatus.setText(getString(com.tuankiet.myapplication.R.string.message_updated_at) + timeStr + getString(com.tuankiet.myapplication.R.string.message_background_sync_every_15_minutes));
        } else {
            binding.tvSyncStatus.setText(getString(com.tuankiet.myapplication.R.string.message_automatic_sync_every_15_minutes));
        }
    }

    private void setupAutoReplyControls() {
        boolean enabled = prefManager.isControlledAutoReplyEnabled();
        binding.switchAutoReplyMode.setChecked(enabled);
        updateAutoReplyModeVisuals(enabled);

        binding.switchAutoReplyMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefManager.setControlledAutoReplyEnabled(isChecked);
            updateAutoReplyModeVisuals(isChecked);
            if (getContext() != null) {
                Toast.makeText(
                        getContext(),
                        isChecked
                                ? getString(com.tuankiet.myapplication.R.string.message_auto_reply_enabled_praise_and_faqs_only)
                                : getString(com.tuankiet.myapplication.R.string.message_auto_reply_disabled_all_comments_require_manual_approval),
                        Toast.LENGTH_SHORT
                ).show();
            }
        });

        binding.btnRunControlledAutoReply.setOnClickListener(v -> runControlledAutoReplyBatch());
    }

    private void updateAutoReplyModeVisuals(boolean enabled) {
        if (binding == null) return;
        binding.tvAutoReplyModeHint.setText(enabled
                ? getString(com.tuankiet.myapplication.R.string.message_on_praise_and_faqs_only_negative_personal_and_uncertain_content_b)
                : getString(com.tuankiet.myapplication.R.string.message_off_ai_classification_and_suggestions_only));
        binding.btnRunControlledAutoReply.setEnabled(enabled && !isBotRunning);
        binding.btnRunControlledAutoReply.setAlpha(enabled && !isBotRunning ? 1.0f : 0.55f);
    }

    /**
     * Thực thi chế độ Tự động trả lời có kiểm soát (F6):
     * - CHỈ tự động trả lời nhóm Khen ngợi (PRAISE) và Câu hỏi thường gặp (FAQ QUESTION)
     *   khi độ tin cậy AI >= 75% và KHÔNG chứa thông tin cá nhân / rủi ro.
     * - TUYỆT ĐỐI KHÔNG tự trả lời: Tiêu cực, Spam, Góp ý, Câu hỏi chuyên sâu (non-FAQ),
     *   bình luận chứa thông tin cá nhân (PII) hoặc AI chưa chắc chắn (< 75%).
     */
    private void runControlledAutoReplyBatch() {
        if (isBotRunning || binding == null || !isAdded()) return;
        if (!prefManager.isControlledAutoReplyEnabled()) {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_enable_controlled_auto_reply_first), Toast.LENGTH_SHORT).show();
            return;
        }

        isBotRunning = true;
        binding.btnRunControlledAutoReply.setEnabled(false);
        binding.btnRunControlledAutoReply.setAlpha(0.6f);

        final String threadsToken = prefManager.getThreadsToken();
        final String fbPageToken = prefManager.getFacebookPageToken();

        if (backgroundExecutor.isShutdown()) {
            isBotRunning = false;
            binding.btnRunControlledAutoReply.setText(getString(com.tuankiet.myapplication.R.string.ui_run_controlled_auto_reply));
            updateAutoReplyModeVisuals(prefManager.isControlledAutoReplyEnabled());
            return;
        }
        backgroundExecutor.execute(() -> {
            List<CommentItem> comments = repository.getComments();
            int autoRepliedPraise = 0;
            int autoRepliedFaq = 0;
            int blockedNegative = 0;
            int blockedSpam = 0;
            int blockedPii = 0;
            int blockedLowConfidence = 0;
            int blockedSuggestionOrComplex = 0;
            int apiFailedCount = 0;
            int liveApiSentCount = 0;

            for (CommentItem c : comments) {
                if (!InboxFilterHelper.matchesChannel(c, InboxFilterHelper.CHANNEL_ALL) || c.isAnswered()) {
                    continue;
                }

                CommentSafetyPolicy.AutoReplyDecision decision = CommentSafetyPolicy.evaluateAutoReply(c);
                if (!decision.allowed) {
                    if (CommentSafetyPolicy.CODE_BLOCKED_NEGATIVE.equals(decision.reasonCode)) {
                        blockedNegative++;
                    } else if (CommentSafetyPolicy.CODE_BLOCKED_SPAM.equals(decision.reasonCode)) {
                        blockedSpam++;
                    } else if (CommentSafetyPolicy.CODE_BLOCKED_PII.equals(decision.reasonCode)) {
                        blockedPii++;
                    } else if (CommentSafetyPolicy.CODE_BLOCKED_LOW_CONFIDENCE.equals(decision.reasonCode)) {
                        blockedLowConfidence++;
                    } else {
                        blockedSuggestionOrComplex++;
                    }
                    continue;
                }

                String reply = c.getAiSuggestedReply();
                if (reply == null || reply.trim().isEmpty()) {
                    CommentSafetyPolicy.CommentAnalysis analysis = orchestrator.analyzeCommentSync(
                            c.getPlatform(), c.getPostTitle(), c.getPostContent(), c.getAuthorName(), c.getContent()
                    );
                    CommentSafetyPolicy.applyAnalysisToComment(c, analysis);
                    repository.updateCommentAnalysis(c);

                    // Re-evaluate after fresh AI analysis (strict safety re-check)
                    decision = CommentSafetyPolicy.evaluateAutoReply(c);
                    if (!decision.allowed) {
                        blockedLowConfidence++;
                        continue;
                    }
                    reply = c.getAiSuggestedReply();
                }

                if (reply == null || reply.trim().isEmpty()) {
                    blockedLowConfidence++;
                    continue;
                }

                String remoteId = c.getEffectiveExternalCommentId();
                boolean sent = true;
                if (remoteId != null) {
                    if (c.getPlatform() == SocialPlatform.THREADS && threadsToken != null && !threadsToken.isEmpty()) {
                        String pubId = RealSocialPublisher.replyToThreadsCommentSync(threadsToken, remoteId, reply);
                        sent = (pubId != null);
                        if (sent) liveApiSentCount++;
                    } else if (c.getPlatform() == SocialPlatform.FACEBOOK && fbPageToken != null && !fbPageToken.isEmpty()) {
                        String pubId = RealSocialPublisher.replyToFacebookCommentSync(fbPageToken, remoteId, reply);
                        sent = (pubId != null);
                        if (sent) liveApiSentCount++;
                    }
                }

                if (sent) {
                    repository.replyToComment(c.getId(), reply, true);
                    if (CommentSafetyPolicy.CODE_ALLOWED_FAQ.equals(decision.reasonCode)) {
                        autoRepliedFaq++;
                    } else {
                        autoRepliedPraise++;
                    }
                } else {
                    apiFailedCount++;
                }
            }

            final int totalAuto = autoRepliedPraise + autoRepliedFaq;
            final int fPraise = autoRepliedPraise;
            final int fFaq = autoRepliedFaq;
            final int fNeg = blockedNegative;
            final int fPii = blockedPii;
            final int fLowConf = blockedLowConfidence;
            final int fSpam = blockedSpam;
            final int fManual = blockedSuggestionOrComplex;
            final int fApiFail = apiFailedCount;
            final int fLive = liveApiSentCount;

            mainHandler.post(() -> {
                isBotRunning = false;
                if (binding == null || !isAdded()) return;

                binding.btnRunControlledAutoReply.setText(getString(com.tuankiet.myapplication.R.string.ui_run_controlled_auto_reply));
                updateAutoReplyModeVisuals(prefManager.isControlledAutoReplyEnabled());
                loadComments();

                StringBuilder report = new StringBuilder();
                report.append(getString(com.tuankiet.myapplication.R.string.message_controlled_auto_reply_results_n_n));
                report.append(getString(com.tuankiet.myapplication.R.string.message_replied_automatically_2)).append(totalAuto).append(getString(com.tuankiet.myapplication.R.string.message_safe_comments));
                if (totalAuto > 0) {
                    report.append(" (").append(fPraise).append(getString(com.tuankiet.myapplication.R.string.message_praise)).append(fFaq).append(" FAQ)");
                }
                if (fLive > 0) {
                    report.append(getString(com.tuankiet.myapplication.R.string.message_n_sent_to_the_platform)).append(fLive);
                }
                report.append(getString(com.tuankiet.myapplication.R.string.message_n_n_blocked_for_manual_review));
                report.append(getString(com.tuankiet.myapplication.R.string.message_n_negative)).append(fNeg);
                report.append(getString(com.tuankiet.myapplication.R.string.message_n_personal_information)).append(fPii);
                report.append(getString(com.tuankiet.myapplication.R.string.message_n_low_confidence_below_75)).append(fLowConf);
                report.append("\n• Spam: ").append(fSpam);
                report.append(getString(com.tuankiet.myapplication.R.string.message_n_feedback_or_detailed_questions)).append(fManual);
                if (fApiFail > 0) {
                    report.append(getString(com.tuankiet.myapplication.R.string.message_n_n_sending_failed_kept_unanswered)).append(fApiFail);
                }

                com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                        requireContext(),
                        getString(com.tuankiet.myapplication.R.string.message_controlled_auto_reply_results),
                        report.toString().trim(),
                        getString(com.tuankiet.myapplication.R.string.message_confirm),
                        null,
                        null,
                        null
                );
            });
        });
    }

    private void loadComments() {
        cachedComments.clear();
        cachedComments.addAll(repository.getComments());
        adapter.setComments(cachedComments);
        applyAllFilters();
    }

    private void openReplyBottomSheet(CommentItem item) {
        if (!isAdded()) return;
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        DialogReplyCommentBinding dialogBinding = DialogReplyCommentBinding.inflate(getLayoutInflater());
        dialog.setContentView(dialogBinding.getRoot());

        if (item.getPlatform() == SocialPlatform.THREADS) {
            dialogBinding.ivDialogPlatform.setImageResource(R.drawable.ic_threads);
        } else {
            dialogBinding.ivDialogPlatform.setImageResource(R.drawable.ic_facebook);
        }

        dialogBinding.tvDialogAuthorName.setText(item.getAuthorName() + " • " + (item.getTimeAgo() != null ? item.getTimeAgo() : ""));
        dialogBinding.tvDialogPostTitle.setText(getString(com.tuankiet.myapplication.R.string.message_about_post) + (item.getPostTitle() != null ? item.getPostTitle() : getString(com.tuankiet.myapplication.R.string.message_post_2)));
        dialogBinding.tvDialogCommentText.setText(item.getContent());

        final boolean[] manualDraftRevealed = {false};
        final boolean[] extraReplyUnlocked = {false};

        if (!item.isAnswered()
                && !CommentSafetyPolicy.shouldHideAutoSuggestionByDefault(item)
                && item.getAiSuggestedReply() != null
                && !item.getAiSuggestedReply().trim().isEmpty()
                && !CommentSafetyPolicy.shouldShowSafetyAlert(item)) {
            // Điền sẵn gợi ý vào ô soạn thảo để người dùng sửa trực tiếp, tránh lặp 2 khung nội dung y hệt nhau
            dialogBinding.etReplyInput.setText(item.getAiSuggestedReply());
            dialogBinding.etReplyInput.setSelection(dialogBinding.etReplyInput.getText().length());
        }

        bindDialogAnalysisState(dialogBinding, item, manualDraftRevealed[0], extraReplyUnlocked[0]);

        dialogBinding.btnAddExtraReply.setOnClickListener(v -> {
            extraReplyUnlocked[0] = true;
            dialogBinding.etReplyInput.setText("");
            bindDialogAnalysisState(dialogBinding, item, manualDraftRevealed[0], true);
            dialogBinding.etReplyInput.requestFocus();
        });

        // Hiển thị ngắn gọn kênh gửi (API thật hay Demo cục bộ — không lộ ID kỹ thuật)
        String remoteId = item.getEffectiveExternalCommentId();
        String threadsToken = prefManager.getThreadsToken();
        String fbPageToken = prefManager.getFacebookPageToken();
        boolean canSendThreadsApi = item.getPlatform() == SocialPlatform.THREADS
                && remoteId != null && threadsToken != null && !threadsToken.isEmpty();
        boolean canSendFbApi = item.getPlatform() == SocialPlatform.FACEBOOK
                && remoteId != null && fbPageToken != null && !fbPageToken.isEmpty();

        if (canSendThreadsApi) {
            dialogBinding.tvDeliveryChannelHint.setText(getString(com.tuankiet.myapplication.R.string.message_reply_will_be_sent_to_threads));
        } else if (canSendFbApi) {
            dialogBinding.tvDeliveryChannelHint.setText(getString(com.tuankiet.myapplication.R.string.message_reply_will_be_sent_to_facebook));
        } else {
            String platformName = item.getPlatform() != null ? item.getPlatform().getShortName() : "MXH";
            dialogBinding.tvDeliveryChannelHint.setText(getString(com.tuankiet.myapplication.R.string.message_local_demo) + platformName + getString(com.tuankiet.myapplication.R.string.message_connect_an_account_and_sync_published_posts_to_send_replies));
        }

        // Nút "Tạo lại" gợi ý theo ngữ cảnh bài viết bằng AI
        dialogBinding.btnRegenerateSuggestion.setOnClickListener(v -> {
            dialogBinding.btnRegenerateSuggestion.setEnabled(false);
            dialogBinding.tvAiSuggestedText.setVisibility(View.VISIBLE);
            dialogBinding.tvAiSuggestedText.setText(getString(com.tuankiet.myapplication.R.string.message_ai_is_preparing_a_suggestion));
            if (item.getPostContent() == null || item.getPostContent().trim().isEmpty()) {
                item.setPostContent(repository.findPostContentByTitle(item.getPostTitle()));
            }
            orchestrator.analyzeCommentAsync(item, analysis -> {
                if (!dialog.isShowing() || !isAdded()) return;
                dialogBinding.btnRegenerateSuggestion.setEnabled(true);
                CommentSafetyPolicy.applyAnalysisToComment(item, analysis);
                repository.updateCommentAnalysis(item);
                if (!CommentSafetyPolicy.shouldHideAutoSuggestionByDefault(item)
                        && !CommentSafetyPolicy.shouldShowSafetyAlert(item)
                        && item.getAiSuggestedReply() != null) {
                    dialogBinding.etReplyInput.setText(item.getAiSuggestedReply());
                    dialogBinding.etReplyInput.setSelection(dialogBinding.etReplyInput.getText().length());
                }
                bindDialogAnalysisState(dialogBinding, item, manualDraftRevealed[0], extraReplyUnlocked[0]);
                loadComments();
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_classification_and_reply_suggestion_updated), Toast.LENGTH_SHORT).show();
            });
        });

        // Cho phép tạo bản nháp hòa giải (chỉ khi người dùng bấm thủ công cho bình luận Tiêu cực)
        dialogBinding.btnRequestManualDraft.setOnClickListener(v -> {
            manualDraftRevealed[0] = true;
            String draft = item.getAiSuggestedReply();
            if (draft == null || draft.trim().isEmpty()) {
                CommentSafetyPolicy.CommentAnalysis fallback = CommentSafetyPolicy.analyzeCommentLocally(
                        item.getPlatform(), item.getPostTitle(), item.getPostContent(), item.getAuthorName(), item.getContent()
                );
                draft = fallback.suggestedReply;
                item.setAiSuggestedReply(draft);
            }
            if (draft != null && !draft.trim().isEmpty()) {
                bindDialogAnalysisState(dialogBinding, item, true, extraReplyUnlocked[0]);
            }
        });

        dialogBinding.btnDismissDialog.setOnClickListener(v -> dialog.dismiss());

        dialogBinding.btnSendReply.setOnClickListener(v -> {
            String reply = dialogBinding.etReplyInput.getText() != null
                    ? dialogBinding.etReplyInput.getText().toString().trim()
                    : "";
            if (reply.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_a_reply), Toast.LENGTH_SHORT).show();
                return;
            }

            if (canSendThreadsApi) {
                dialogBinding.btnSendReply.setEnabled(false);
                dialogBinding.btnSendReply.setText(getString(com.tuankiet.myapplication.R.string.message_sending_to_threads));
                RealSocialPublisher.replyToThreadsCommentViaApi(threadsToken, remoteId, reply, new RealSocialPublisher.ApiPublishCallback() {
                    @Override
                    public void onSuccess(String realPostUrl, String postId) {
                        repository.replyToComment(item.getId(), reply, false);
                        if (isAdded()) {
                            loadComments();
                            dialog.dismiss();
                            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_reply_sent_on_threads_to) + item.getAuthorName() + "!", Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override
                    public void onError(String errorMessage) {
                        if (isAdded() && dialog.isShowing()) {
                            dialogBinding.btnSendReply.setEnabled(true);
                            dialogBinding.btnSendReply.setText(getString(com.tuankiet.myapplication.R.string.ui_send_reply));
                            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_unable_to_reply_on_threads) + errorMessage, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            } else if (canSendFbApi) {
                dialogBinding.btnSendReply.setEnabled(false);
                dialogBinding.btnSendReply.setText(getString(com.tuankiet.myapplication.R.string.message_sending_to_facebook));
                RealSocialPublisher.replyToFacebookCommentViaApi(fbPageToken, remoteId, reply, new RealSocialPublisher.ApiPublishCallback() {
                    @Override
                    public void onSuccess(String realPostUrl, String postId) {
                        repository.replyToComment(item.getId(), reply, false);
                        if (isAdded()) {
                            loadComments();
                            dialog.dismiss();
                            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_reply_sent_on_facebook_to) + item.getAuthorName() + "!", Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override
                    public void onError(String errorMessage) {
                        if (isAdded() && dialog.isShowing()) {
                            dialogBinding.btnSendReply.setEnabled(true);
                            dialogBinding.btnSendReply.setText(getString(com.tuankiet.myapplication.R.string.ui_send_reply));
                            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_unable_to_reply_on_facebook) + errorMessage, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            } else {
                repository.replyToComment(item.getId(), reply, false);
                loadComments();
                dialog.dismiss();
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_reply_saved_for) + item.getAuthorName() + "!", Toast.LENGTH_SHORT).show();
            }
        });

        dialog.show();
    }

    private void bindDialogAnalysisState(DialogReplyCommentBinding dialogBinding, CommentItem item, boolean manualDraftRevealed, boolean extraReplyUnlocked) {
        CommentAdapter.bindCategoryBadge(dialogBinding.tvDialogCategoryBadge, item);

        CommentSafetyPolicy.AutoReplyDecision decision = CommentSafetyPolicy.evaluateAutoReply(item);
        int confPct = (int) Math.round(item.getAiConfidence() * 100.0);
        String meta = getString(com.tuankiet.myapplication.R.string.message_ai_confidence) + confPct + "% • "
                + (item.isAnswered()
                ? (item.isAutoReplied() ? getString(com.tuankiet.myapplication.R.string.message_replied_automatically_3) : getString(com.tuankiet.myapplication.R.string.message_replied_manually))
                : (decision.allowed ? getString(com.tuankiet.myapplication.R.string.message_eligible_for_auto_reply) : getString(com.tuankiet.myapplication.R.string.message_manual_review_required)));
        dialogBinding.tvDialogAiMeta.setText(meta);

        boolean showAlert = CommentSafetyPolicy.shouldShowSafetyAlert(item);
        boolean isNegative = CommentItem.CATEGORY_NEGATIVE.equalsIgnoreCase(item.getCategory());
        boolean isReadOnlyAnswered = item.isAnswered() && !extraReplyUnlocked;

        if (item.isAnswered()) {
            dialogBinding.cardSentReply.setVisibility(View.VISIBLE);
            dialogBinding.tvSentReplyHeader.setText(item.isAutoReplied()
                    ? getString(com.tuankiet.myapplication.R.string.message_replied_automatically_3)
                    : getString(com.tuankiet.myapplication.R.string.ui_sent_reply_title));
            String sentReply = (item.getReplyText() != null && !item.getReplyText().trim().isEmpty())
                    ? item.getReplyText().trim()
                    : getString(com.tuankiet.myapplication.R.string.message_no_result);
            dialogBinding.tvSentReplyText.setText(sentReply);
            dialogBinding.btnAddExtraReply.setVisibility(isReadOnlyAnswered ? View.VISIBLE : View.GONE);
        } else {
            dialogBinding.cardSentReply.setVisibility(View.GONE);
        }

        if (isReadOnlyAnswered) {
            dialogBinding.cardSafetyAlert.setVisibility(showAlert ? View.VISIBLE : View.GONE);
            if (showAlert) {
                String detail = item.getRiskWarning();
                if (detail == null || detail.trim().isEmpty()) {
                    detail = decision.reasonMessage;
                }
                dialogBinding.tvSafetyAlertDetail.setText(detail);
                dialogBinding.btnRequestManualDraft.setVisibility(View.GONE);
            }
            dialogBinding.cardAiSuggestedReply.setVisibility(View.GONE);
            dialogBinding.etReplyInput.setVisibility(View.GONE);
            dialogBinding.tvDeliveryChannelHint.setVisibility(View.GONE);
            dialogBinding.btnSendReply.setVisibility(View.GONE);
            return;
        }

        dialogBinding.etReplyInput.setVisibility(View.VISIBLE);
        dialogBinding.tvDeliveryChannelHint.setVisibility(View.VISIBLE);
        dialogBinding.btnSendReply.setVisibility(View.VISIBLE);

        boolean hideSuggestion = CommentSafetyPolicy.shouldHideAutoSuggestionByDefault(item)
                && !(isNegative && manualDraftRevealed);

        if (showAlert) {
            dialogBinding.cardSafetyAlert.setVisibility(View.VISIBLE);
            String detail = item.getRiskWarning();
            if (detail == null || detail.trim().isEmpty()) {
                detail = decision.reasonMessage;
            }
            dialogBinding.tvSafetyAlertDetail.setText(detail);
            dialogBinding.btnRequestManualDraft.setVisibility(isNegative && !manualDraftRevealed ? View.VISIBLE : View.GONE);
        } else {
            dialogBinding.cardSafetyAlert.setVisibility(View.GONE);
        }

        if (hideSuggestion) {
            dialogBinding.cardAiSuggestedReply.setVisibility(View.GONE);
            dialogBinding.etReplyInput.setHint(
                    CommentItem.CATEGORY_SPAM.equalsIgnoreCase(item.getCategory())
                            ? getString(com.tuankiet.myapplication.R.string.message_consider_ignoring_spam_or_enter_a_manual_reply)
                            : getString(com.tuankiet.myapplication.R.string.message_enter_a_reply_after_careful_review)
            );
        } else {
            dialogBinding.cardAiSuggestedReply.setVisibility(View.VISIBLE);
            dialogBinding.tvAiSuggestedLabel.setText(
                    isNegative
                            ? getString(com.tuankiet.myapplication.R.string.message_suggested_conciliatory_draft_manual_review_only)
                            : (showAlert
                            ? getString(com.tuankiet.myapplication.R.string.message_cautious_ai_suggestion_manual_review_only)
                            : getString(com.tuankiet.myapplication.R.string.ui_ai_suggestion_compact))
            );
            String suggested = item.getAiSuggestedReply();
            if (suggested == null || suggested.trim().isEmpty()) {
                suggested = getString(com.tuankiet.myapplication.R.string.message_thank_you_for_your_interest_and_comment);
            }
            String currentInput = dialogBinding.etReplyInput.getText() != null
                    ? dialogBinding.etReplyInput.getText().toString().trim()
                    : "";
            boolean alreadySameInInput = !currentInput.isEmpty() && currentInput.equals(suggested.trim());
            dialogBinding.tvAiSuggestedText.setText(suggested);
            dialogBinding.tvAiSuggestedText.setVisibility(alreadySameInInput ? View.GONE : View.VISIBLE);
            dialogBinding.btnApplySuggestion.setVisibility(alreadySameInInput ? View.GONE : View.VISIBLE);

            final String finalSuggested = suggested;
            dialogBinding.btnApplySuggestion.setOnClickListener(v -> {
                dialogBinding.etReplyInput.setText(finalSuggested);
                dialogBinding.etReplyInput.setSelection(finalSuggested.length());
                dialogBinding.tvAiSuggestedText.setVisibility(View.GONE);
                dialogBinding.btnApplySuggestion.setVisibility(View.GONE);
            });
            dialogBinding.etReplyInput.setHint(getString(com.tuankiet.myapplication.R.string.message_edit_the_suggestion_or_enter_your_reply));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!com.tuankiet.myapplication.util.NetworkUtils.isNetworkAvailable(requireContext())) {
            android.widget.Toast.makeText(requireContext(), getString(com.tuankiet.myapplication.R.string.message_offline_showing_saved_data), android.widget.Toast.LENGTH_SHORT).show();
        }
        loadComments();
        updateSyncStatusLabel();
        openPendingCommentIfNeeded();
        RealSocialPublisher.setOnCommentsUpdatedListener(() -> {
            if (binding != null && isAdded()) {
                loadComments();
                updateSyncStatusLabel();
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        RealSocialPublisher.setOnCommentsUpdatedListener(null);
        binding = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        backgroundExecutor.shutdownNow();
    }
}
