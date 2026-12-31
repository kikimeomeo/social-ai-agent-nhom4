package com.tuankiet.myapplication.ui.preview;

import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.tabs.TabLayout;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.agent.PostReviewPolicy;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.databinding.DialogPreviewBinding;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.model.WebImageOption;
import com.tuankiet.myapplication.util.AppDialogHelper;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;

public class PreviewDialogFragment extends DialogFragment {

    private static final String ARG_CONTENT = "ARG_CONTENT";
    private static final String ARG_POST = "ARG_POST";
    private static final String ARG_INITIAL_PLATFORM = "ARG_INITIAL_PLATFORM";

    public interface OnPreviewActionListener {
        default void onPostUpdated(Post updatedPost) {}
        default void onApprovedForPublish(Post approvedPost, SocialPlatform activePlatform) {}
        default void onPostDeleted(Post deletedPost) {}
    }

    private DialogPreviewBinding binding;
    private AIAgentOrchestrator orchestrator;
    private OnPreviewActionListener actionListener;

    private Post workingPost;
    private SocialPlatform activePlatform = SocialPlatform.FACEBOOK;
    private boolean isReadOnlyMode = false;
    private boolean isSyncingText = false;
    private boolean isAiRewriteBusy = false;
    private boolean isImageBusy = false;
    private boolean closeHandled = false;
    private String previousTextBeforeRewrite = null;
    private String baseContentForHookOptions = null;

    public static PreviewDialogFragment newInstance(String content) {
        return newInstance(content, SocialPlatform.THREADS);
    }

    public static PreviewDialogFragment newInstance(String content, SocialPlatform platform) {
        PreviewDialogFragment fragment = new PreviewDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CONTENT, content != null ? content : "");
        args.putString(ARG_INITIAL_PLATFORM, (platform != null ? platform : SocialPlatform.THREADS).name());
        fragment.setArguments(args);
        return fragment;
    }

    public static PreviewDialogFragment newInstance(Post post, SocialPlatform initialPlatform) {
        PreviewDialogFragment fragment = new PreviewDialogFragment();
        Bundle args = new Bundle();
        if (post != null) {
            args.putSerializable(ARG_POST, post);
        }
        SocialPlatform chosen = initialPlatform != null ? initialPlatform : SocialPlatform.FACEBOOK;
        args.putString(ARG_INITIAL_PLATFORM, chosen.name());
        fragment.setArguments(args);
        return fragment;
    }

    public void setOnPreviewActionListener(OnPreviewActionListener listener) {
        this.actionListener = listener;
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog != null && dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = DialogPreviewBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        orchestrator = new AIAgentOrchestrator(requireContext());

        initWorkingState();
        if (savedInstanceState != null && savedInstanceState.getSerializable("preview_working_post") instanceof Post) {
            workingPost = (Post) savedInstanceState.getSerializable("preview_working_post");
            activePlatform = SocialPlatform.valueOf(savedInstanceState.getString("preview_platform", SocialPlatform.FACEBOOK.name()));
            isReadOnlyMode = isPostReadOnly(workingPost);
        }
        setupPlatformTabs();
        if (isReadOnlyMode) {
            applyReadOnlyUi();
        } else {
            setupLiveCharCounterAndSafety();
            setupAIRewriteButtons();
            setupImageRegeneration();
        }
        setupActionButtons();

        bindActivePlatformUi();
        bindImagePreview();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        if (workingPost != null) {
            if (binding != null && !isChannelReadOnly(workingPost, activePlatform)) {
                saveActiveEditorTextToPost();
            }
            outState.putSerializable("preview_working_post", workingPost);
            outState.putString("preview_platform", activePlatform.name());
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        persistWorkingChangesOnClose();
        super.onCancel(dialog);
    }

    private boolean isPostReadOnly(@Nullable Post post) {
        return PostReviewPolicy.isPostReadOnly(post);
    }

    private boolean isChannelReadOnly(@Nullable Post post, @NonNull SocialPlatform platform) {
        return PostReviewPolicy.isChannelReadOnly(post, platform);
    }

    private void applyReadOnlyUi() {
        if (binding == null) return;
        binding.tvPreviewTitle.setText(getString(R.string.ui_post_detail_title));
        binding.bannerSafetyGate.setVisibility(View.GONE);
        binding.tilPostContent.setVisibility(View.GONE);
        binding.cardPostContentReadOnly.setVisibility(View.VISIBLE);
        binding.tvCharCounter.setVisibility(View.GONE);
        binding.cardPreviewSafetyWarning.setVisibility(View.GONE);
        binding.tvAiToolTitle.setVisibility(View.GONE);
        binding.tvAiToolSubtitle.setVisibility(View.GONE);
        binding.hsvAiTools.setVisibility(View.GONE);
        binding.layoutHookOptionsPanel.setVisibility(View.GONE);
        binding.btnRegenerateImage.setVisibility(View.GONE);
        binding.tvPreviewImagePrompt.setVisibility(View.GONE);
        binding.btnUndoRewrite.setVisibility(View.GONE);
        binding.btnDeleteDraft.setVisibility(View.GONE);

        binding.btnDismiss.setText(getString(R.string.ui_close));
        updateActionButtonsForActiveTab();
    }

    private void updateActionButtonsForActiveTab() {
        if (binding == null) return;
        boolean tabReadOnly = isChannelReadOnly(workingPost, activePlatform);
        binding.btnDismiss.setText(isReadOnlyMode
                ? getString(R.string.ui_close)
                : getString(R.string.ui_close_keep_draft));
        binding.btnDeleteDraft.setVisibility(
                PostReviewPolicy.canDeletePost(workingPost) ? View.VISIBLE : View.GONE
        );

        if (tabReadOnly) {
            String url = resolveOriginalUrlForActivePlatform();
            if (url != null && !url.isEmpty()) {
                binding.btnSave.setVisibility(View.VISIBLE);
                binding.btnSave.setEnabled(true);
                binding.btnSave.setText(getString(R.string.ui_open_original_post));
            } else {
                binding.btnSave.setVisibility(View.GONE);
            }
        } else {
            binding.btnSave.setVisibility(View.VISIBLE);
            binding.btnSave.setEnabled(!isAiRewriteBusy && !isImageBusy);
            String chStatus = activePlatform == SocialPlatform.THREADS
                    ? (workingPost != null ? workingPost.getThreadsChannelStatus() : null)
                    : (workingPost != null ? workingPost.getFbChannelStatus() : null);
            boolean isRetry = workingPost != null
                    && (Post.STATUS_FAILED.equalsIgnoreCase(workingPost.getStatus())
                    || Post.STATUS_FAILED.equalsIgnoreCase(chStatus));
            binding.btnSave.setText(isRetry
                    ? getString(R.string.f4_btn_approve_and_retry)
                    : getString(R.string.ui_confirm_approval));
        }
    }

    @Nullable
    private String resolveOriginalUrlForActivePlatform() {
        if (workingPost == null) return null;
        String preferred = (activePlatform == SocialPlatform.THREADS)
                ? workingPost.getThreadsPostUrl()
                : workingPost.getFbPostUrl();
        if (isValidHttpUrl(preferred)) return preferred.trim();
        if (isReadOnlyMode) {
            if (isValidHttpUrl(workingPost.getFbPostUrl())) return workingPost.getFbPostUrl().trim();
            if (isValidHttpUrl(workingPost.getThreadsPostUrl())) return workingPost.getThreadsPostUrl().trim();
        }
        return null;
    }

    private boolean isValidHttpUrl(@Nullable String url) {
        if (url == null) return false;
        String u = url.trim();
        return u.startsWith("http://") || u.startsWith("https://");
    }

    private void initWorkingState() {
        Bundle args = getArguments();
        String platformName = args != null ? args.getString(ARG_INITIAL_PLATFORM, SocialPlatform.FACEBOOK.name()) : SocialPlatform.FACEBOOK.name();
        try {
            activePlatform = SocialPlatform.valueOf(platformName);
        } catch (Exception ignored) {
            activePlatform = SocialPlatform.FACEBOOK;
        }
        if (activePlatform == SocialPlatform.LINKEDIN) {
            activePlatform = SocialPlatform.THREADS;
        }

        Post argPost = args != null ? (Post) args.getSerializable(ARG_POST) : null;
        if (argPost != null) {
            isReadOnlyMode = isPostReadOnly(argPost);
            workingPost = clonePost(argPost);
            if (!isReadOnlyMode && isChannelReadOnly(workingPost, activePlatform)) {
                if (activePlatform == SocialPlatform.FACEBOOK
                        && workingPost.isTargetThreads()
                        && !isChannelReadOnly(workingPost, SocialPlatform.THREADS)) {
                    activePlatform = SocialPlatform.THREADS;
                } else if (activePlatform == SocialPlatform.THREADS
                        && workingPost.isTargetFacebook()
                        && !isChannelReadOnly(workingPost, SocialPlatform.FACEBOOK)) {
                    activePlatform = SocialPlatform.FACEBOOK;
                }
            }
        } else {
            isReadOnlyMode = false;
            workingPost = new Post();
            String initialContent = args != null ? args.getString(ARG_CONTENT, "") : "";
            workingPost.setTopic(getString(R.string.message_post_preview));
            workingPost.setTone(getString(R.string.tone_expert));
            workingPost.setLanguage(getString(R.string.lang_vi));
            workingPost.setStatus(Post.STATUS_DRAFT);
            workingPost.setUserApproved(false);
            if (activePlatform == SocialPlatform.THREADS) {
                workingPost.setTargetThreads(true);
                workingPost.setContentThreads(initialContent);
            } else {
                workingPost.setTargetFacebook(true);
                workingPost.setContentFacebook(initialContent);
            }
        }
    }

    private Post clonePost(Post src) {
        Post copy = new Post();
        copy.setId(src.getId());
        copy.setTopic(src.getTopic());
        copy.setTone(src.getTone());
        copy.setLanguage(src.getLanguage());
        copy.setGoal(src.getGoal());
        copy.setTargetAudience(src.getTargetAudience());
        copy.setContentFacebook(src.getContentFacebook());
        copy.setContentThreads(src.getContentThreads());
        copy.setContentLinkedIn(src.getContentLinkedIn());
        copy.setStatus(src.getStatus());
        copy.setTargetFacebook(src.isTargetFacebook());
        copy.setTargetThreads(src.isTargetThreads());
        copy.setTargetLinkedIn(src.isTargetLinkedIn());
        copy.setCreatedAt(src.getCreatedAt());
        copy.setImageUrl(src.getImageUrl());
        copy.setImagePrompt(src.getImagePrompt());
        copy.setImageOptions(src.getImageOptions());
        copy.setImageVariantIndex(src.getImageVariantIndex());
        copy.setReachCount(src.getReachCount());
        copy.setLikeCount(src.getLikeCount());
        copy.setCommentCount(src.getCommentCount());
        copy.setShareCount(src.getShareCount());
        copy.setPublishedFacebook(src.isPublishedFacebook());
        copy.setPublishedThreads(src.isPublishedThreads());
        copy.setPublishedLinkedIn(src.isPublishedLinkedIn());
        copy.setFbPostId(src.getFbPostId());
        copy.setThreadsPostId(src.getThreadsPostId());
        copy.setFbPostUrl(src.getFbPostUrl());
        copy.setThreadsPostUrl(src.getThreadsPostUrl());
        copy.setIdempotencyKey(src.getIdempotencyKey());
        copy.setPublishError(src.getPublishError());
        copy.setRetryCount(src.getRetryCount());
        copy.setFbChannelStatus(src.getFbChannelStatus());
        copy.setThreadsChannelStatus(src.getThreadsChannelStatus());
        copy.setFbError(src.getFbError());
        copy.setThreadsError(src.getThreadsError());
        copy.setUserApproved(isReadOnlyMode ? src.isUserApproved() : false);
        return copy;
    }

    private void setupPlatformTabs() {
        boolean showFb = workingPost == null || workingPost.isTargetFacebook()
                || (workingPost.getContentFacebook() != null && !workingPost.getContentFacebook().trim().isEmpty());
        boolean showTh = workingPost == null || workingPost.isTargetThreads()
                || (workingPost.getContentThreads() != null && !workingPost.getContentThreads().trim().isEmpty());
        if (!showFb && !showTh) {
            showFb = true;
        }

        binding.tabPreviewPlatform.removeAllTabs();
        if (showFb) {
            TabLayout.Tab fbTab = binding.tabPreviewPlatform.newTab().setText(getString(R.string.channel_facebook));
            fbTab.setTag(SocialPlatform.FACEBOOK);
            binding.tabPreviewPlatform.addTab(fbTab);
        }
        if (showTh) {
            TabLayout.Tab thTab = binding.tabPreviewPlatform.newTab().setText(getString(R.string.f4_tab_threads_limit));
            thTab.setTag(SocialPlatform.THREADS);
            binding.tabPreviewPlatform.addTab(thTab);
        }

        binding.cardPreviewPlatformTabs.setVisibility(
                binding.tabPreviewPlatform.getTabCount() > 1 ? View.VISIBLE : View.GONE
        );

        if (activePlatform == SocialPlatform.THREADS && !showTh) {
            activePlatform = SocialPlatform.FACEBOOK;
        } else if (activePlatform == SocialPlatform.FACEBOOK && !showFb) {
            activePlatform = SocialPlatform.THREADS;
        }

        for (int i = 0; i < binding.tabPreviewPlatform.getTabCount(); i++) {
            TabLayout.Tab tab = binding.tabPreviewPlatform.getTabAt(i);
            if (tab != null && tab.getTag() == activePlatform) {
                tab.select();
                break;
            }
        }

        binding.tabPreviewPlatform.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                if (!isChannelReadOnly(workingPost, activePlatform)) {
                    saveActiveEditorTextToPost();
                }
                Object tag = tab.getTag();
                activePlatform = (tag instanceof SocialPlatform) ? (SocialPlatform) tag : SocialPlatform.FACEBOOK;
                previousTextBeforeRewrite = null;
                baseContentForHookOptions = null;
                binding.btnUndoRewrite.setVisibility(View.GONE);
                binding.layoutHookOptionsPanel.setVisibility(View.GONE);
                bindActivePlatformUi();
                bindImagePreview();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });
    }

    private String resolveChannelSubInfo(SocialPlatform platform) {
        String platformLabel = (platform == SocialPlatform.THREADS)
                ? getString(R.string.filter_threads)
                : getString(R.string.channel_facebook);
        if (workingPost != null) {
            if (PostReviewPolicy.isChannelPublished(workingPost, platform)
                    || Post.STATUS_HANDED_OFF.equalsIgnoreCase(workingPost.getStatus())) {
                return getString(R.string.f4_channel_status_format, getString(R.string.ui_status_published), platformLabel);
            }
            String chStatus = (platform == SocialPlatform.THREADS)
                    ? workingPost.getThreadsChannelStatus()
                    : workingPost.getFbChannelStatus();
            if (Post.STATUS_PUBLISHING.equalsIgnoreCase(chStatus)) {
                return getString(R.string.f4_channel_status_format, getString(R.string.message_publishing_3), platformLabel);
            }
            if (Post.STATUS_FAILED.equalsIgnoreCase(chStatus)) {
                return getString(R.string.f4_status_failed_channel, platformLabel);
            }
            if (Post.STATUS_PENDING.equalsIgnoreCase(chStatus)) {
                return getString(R.string.f4_channel_status_format, getString(R.string.message_queued_offline), platformLabel);
            }
        }
        return (platform == SocialPlatform.THREADS)
                ? getString(R.string.message_just_now_open_conversation_up_to_500_characters)
                : getString(R.string.message_just_now_public_up_to_63_206_characters);
    }

    private void bindActivePlatformUi() {
        if (binding == null || workingPost == null) return;

        boolean tabReadOnly = isChannelReadOnly(workingPost, activePlatform);
        binding.tvPreviewTitle.setText(isReadOnlyMode
                ? getString(R.string.ui_post_detail_title)
                : getString(R.string.ui_preview_and_review_post));
        binding.bannerSafetyGate.setVisibility(tabReadOnly ? View.GONE : View.VISIBLE);

        String content;
        if (activePlatform == SocialPlatform.THREADS) {
            binding.ivPreviewPlatformIcon.setImageResource(R.drawable.ic_threads);
            binding.tvPreviewAuthorName.setText(resolvePreviewAuthorLabel(SocialPlatform.THREADS));
            binding.tvPreviewSubInfo.setText(resolveChannelSubInfo(SocialPlatform.THREADS));
            content = workingPost.getContentThreads();
            if (content.isEmpty() && !workingPost.getContentFacebook().isEmpty() && !workingPost.isTargetThreads()) {
                content = workingPost.getContentFacebook();
            }
        } else {
            binding.ivPreviewPlatformIcon.setImageResource(R.drawable.ic_facebook);
            binding.tvPreviewAuthorName.setText(resolvePreviewAuthorLabel(SocialPlatform.FACEBOOK));
            binding.tvPreviewSubInfo.setText(resolveChannelSubInfo(SocialPlatform.FACEBOOK));
            content = workingPost.getContentFacebook();
        }

        isSyncingText = true;
        binding.etPostContent.setText(content);
        if (binding.etPostContent.getText() != null) {
            binding.etPostContent.setSelection(binding.etPostContent.getText().length());
        }
        isSyncingText = false;

        if (tabReadOnly) {
            binding.tilPostContent.setVisibility(View.GONE);
            binding.cardPostContentReadOnly.setVisibility(View.VISIBLE);
            binding.tvPostContentReadOnly.setText(content != null ? content : "");
            binding.tvCharCounter.setVisibility(View.GONE);
            binding.cardPreviewSafetyWarning.setVisibility(View.GONE);
            binding.tvAiToolTitle.setVisibility(View.GONE);
            binding.tvAiToolSubtitle.setVisibility(View.GONE);
            binding.hsvAiTools.setVisibility(View.GONE);
            binding.layoutHookOptionsPanel.setVisibility(View.GONE);
            binding.btnUndoRewrite.setVisibility(View.GONE);
            binding.btnRegenerateImage.setVisibility(View.GONE);
            updateActionButtonsForActiveTab();
            return;
        }

        binding.cardPostContentReadOnly.setVisibility(View.GONE);
        binding.tilPostContent.setVisibility(View.VISIBLE);
        binding.tvCharCounter.setVisibility(View.VISIBLE);
        binding.tvAiToolTitle.setVisibility(View.VISIBLE);
        binding.tvAiToolSubtitle.setVisibility(View.VISIBLE);
        binding.hsvAiTools.setVisibility(View.VISIBLE);
        binding.btnRegenerateImage.setVisibility(View.VISIBLE);

        updateCharCounterAndSafety(content);
        updateActionButtonsForActiveTab();
    }

    private String resolvePreviewAuthorLabel(SocialPlatform platform) {
        if (!isAdded()) {
            return platform == SocialPlatform.THREADS ? "@threads_channel (Threads)" : "Facebook Page";
        }
        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(requireContext());
        java.util.List<com.tuankiet.myapplication.model.SocialAccount> accounts =
                DatabaseHelper.getInstance(requireContext()).getAllAccounts();

        if (platform == SocialPlatform.THREADS) {
            String prefUsername = prefs.getThreadsUsername();
            if (prefUsername != null && !prefUsername.trim().isEmpty()
                    && !"threads_user".equalsIgnoreCase(prefUsername.trim())) {
                String handle = prefUsername.trim();
                if (!handle.startsWith("@")) {
                    handle = "@" + handle;
                }
                return getString(R.string.f4_author_threads_format, handle);
            }
            for (com.tuankiet.myapplication.model.SocialAccount acc : accounts) {
                if (acc.getPlatform() == SocialPlatform.THREADS) {
                    String candidate = (acc.getHandle() != null && !acc.getHandle().trim().isEmpty())
                            ? acc.getHandle().trim()
                            : (acc.getAccountName() != null ? acc.getAccountName().trim() : "");
                    if (!candidate.isEmpty()) {
                        if (!candidate.startsWith("@")) {
                            candidate = "@" + candidate;
                        }
                        return getString(R.string.f4_author_threads_format, candidate);
                    }
                }
            }
            return getString(R.string.f4_default_threads_author);
        }

        String prefPageName = prefs.getFacebookPageName();
        if (prefPageName != null && !prefPageName.trim().isEmpty()) {
            return getString(R.string.f4_author_fb_format, prefPageName.trim());
        }
        for (com.tuankiet.myapplication.model.SocialAccount acc : accounts) {
            if (acc.getPlatform() == SocialPlatform.FACEBOOK
                    && acc.getAccountName() != null
                    && !acc.getAccountName().trim().isEmpty()) {
                return getString(R.string.f4_author_fb_format, acc.getAccountName().trim());
            }
        }
        return getString(R.string.channel_facebook);
    }

    private void bindImagePreview() {
        if (binding == null || workingPost == null || !isAdded()) return;
        boolean tabReadOnly = isChannelReadOnly(workingPost, activePlatform);
        String prompt = workingPost.getImagePrompt();
        binding.tvPreviewImagePrompt.setText(
                prompt != null && !prompt.trim().isEmpty()
                        ? getString(R.string.message_image_prompt_2) + prompt.trim()
                        : getString(R.string.message_no_image_prompt_yet_tap_generate_image_again_to_create_one)
        );
        binding.btnRegenerateImage.setVisibility(tabReadOnly ? View.GONE : View.VISIBLE);

        String imageUrl = workingPost.getImageUrl();
        if (imageUrl != null && !imageUrl.trim().isEmpty()) {
            binding.layoutImageHeader.setVisibility(View.VISIBLE);
            binding.cardPreviewImage.setVisibility(View.VISIBLE);
            binding.tvPreviewImageSource.setText(PostIllustrationGenerator.sourceLabel(requireContext(), workingPost));
            bindWebImageChoices();
            PostIllustrationGenerator.loadIntoImageView(requireContext(), imageUrl, binding.ivPreviewImage, null);
        } else if (tabReadOnly) {
            binding.layoutImageHeader.setVisibility(View.GONE);
            binding.cardPreviewImage.setVisibility(View.GONE);
            binding.webImageChoices.setVisibility(View.GONE);
        } else {
            binding.layoutImageHeader.setVisibility(View.VISIBLE);
            binding.cardPreviewImage.setVisibility(View.VISIBLE);
            binding.webImageChoices.setVisibility(View.GONE);
            binding.tvPreviewImageSource.setText(getString(R.string.message_no_illustration_yet_tap_generate_image_again_to_create_one));
            binding.ivPreviewImage.setImageResource(R.drawable.bg_image_placeholder);
        }
    }

    private void bindWebImageChoices() {
        if (binding == null || !isAdded() || workingPost == null) return;
        boolean tabReadOnly = isChannelReadOnly(workingPost, activePlatform);
        WebImageChoices.bind(binding.webImageChoices, workingPost, tabReadOnly, () -> {
            if (binding == null || !isAdded() || workingPost == null) return;
            WebImageOption selected = workingPost.getSelectedWebImage();
            binding.tvPreviewImageSource.setText(
                    selected != null && selected.provider != null && !selected.provider.trim().isEmpty()
                            ? selected.provider
                            : PostIllustrationGenerator.sourceLabel(requireContext(), workingPost)
            );
            PostIllustrationGenerator.loadIntoImageView(requireContext(), workingPost.getImageUrl(), binding.ivPreviewImage, null);
            bindWebImageChoices();
        });
        WebImageChoices.setEnabled(binding.webImageChoices, !isImageBusy && !tabReadOnly);
    }

    // Bộ đếm ký tự chuẩn xác theo giới hạn Threads (500) & Facebook (63,206) + Cảnh báo an toàn
    private void setupLiveCharCounterAndSafety() {
        binding.etPostContent.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (isSyncingText || binding == null || isChannelReadOnly(workingPost, activePlatform)) return;
                String currentText = s != null ? s.toString() : "";
                saveTextToPlatform(currentText);
                workingPost.setUserApproved(false);
                updateCharCounterAndSafety(currentText);
            }
        });
    }

    private void updateCharCounterAndSafety(String content) {
        if (binding == null || !isAdded()) return;
        PostReviewPolicy.CharCountResult countResult = PostReviewPolicy.evaluateCharCount(requireContext(), content, activePlatform);
        binding.tvCharCounter.setText(countResult.formattedCounter);

        if (countResult.isOverLimit) {
            binding.tvCharCounter.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_red));
        } else if (countResult.isNearLimit) {
            binding.tvCharCounter.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_amber));
        } else {
            binding.tvCharCounter.setTextColor(Color.parseColor("#64748B"));
        }

        PostReviewPolicy.SafetyCheckResult safety = PostReviewPolicy.checkPostSafety(requireContext(), content);
        if (safety.hasWarning && safety.warningMessage != null) {
            binding.cardPreviewSafetyWarning.setVisibility(View.VISIBLE);
            binding.tvPreviewSafetyWarning.setText(safety.warningMessage);
            if (safety.isHighRisk()) {
                int redBg = ContextCompat.getColor(requireContext(), R.color.status_red_bg);
                int redAccent = ContextCompat.getColor(requireContext(), R.color.status_red);
                binding.cardPreviewSafetyWarning.setCardBackgroundColor(redBg);
                binding.cardPreviewSafetyWarning.setStrokeColor(redAccent);
                binding.ivPreviewSafetyIcon.setColorFilter(redAccent);
                binding.tvPreviewSafetyWarning.setTextColor(Color.parseColor("#9F1239"));
            } else {
                int amberBg = ContextCompat.getColor(requireContext(), R.color.status_amber_bg);
                int amberAccent = ContextCompat.getColor(requireContext(), R.color.status_amber);
                binding.cardPreviewSafetyWarning.setCardBackgroundColor(amberBg);
                binding.cardPreviewSafetyWarning.setStrokeColor(amberAccent);
                binding.ivPreviewSafetyIcon.setColorFilter(amberAccent);
                binding.tvPreviewSafetyWarning.setTextColor(Color.parseColor("#92400E"));
            }
        } else {
            binding.cardPreviewSafetyWarning.setVisibility(View.GONE);
        }
    }

    // Kết nối API LLM thật cho công cụ viết lại (Ngắn hơn, Trang trọng hơn) & Gợi ý 3 phương án Hook (#49)
    private void setupAIRewriteButtons() {
        binding.btnShorten.setOnClickListener(v -> triggerRealAiRewrite(PostReviewPolicy.REWRITE_SHORTER));
        binding.btnFormal.setOnClickListener(v -> triggerRealAiRewrite(PostReviewPolicy.REWRITE_FORMAL));
        binding.btnChangeHook.setOnClickListener(v -> triggerThreeHookOptions());
        binding.tvCloseHookOptions.setOnClickListener(v -> {
            if (binding != null) {
                binding.layoutHookOptionsPanel.setVisibility(View.GONE);
            }
        });

        binding.btnUndoRewrite.setOnClickListener(v -> {
            if (previousTextBeforeRewrite != null && binding != null
                    && !isChannelReadOnly(workingPost, activePlatform)) {
                binding.etPostContent.setText(previousTextBeforeRewrite);
                if (binding.etPostContent.getText() != null) {
                    binding.etPostContent.setSelection(binding.etPostContent.getText().length());
                }
                saveTextToPlatform(activePlatform, previousTextBeforeRewrite);
                updateCharCounterAndSafety(previousTextBeforeRewrite);
                previousTextBeforeRewrite = null;
                binding.btnUndoRewrite.setVisibility(View.GONE);
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_previous_content_restored), Toast.LENGTH_SHORT).show();
                highlightSelectedHookCard(-1);
            }
        });
    }

    private void triggerThreeHookOptions() {
        if (binding == null || isAiRewriteBusy || isChannelReadOnly(workingPost, activePlatform)) return;

        final SocialPlatform targetPlatform = activePlatform;
        final String currentText = binding.etPostContent.getText() != null
                ? binding.etPostContent.getText().toString()
                : "";
        if (currentText.trim().isEmpty()) {
            Toast.makeText(getContext(), getString(R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
            return;
        }

        baseContentForHookOptions = currentText;
        setRewriteLoadingState(true, getString(R.string.f4_hook_generating_status));

        orchestrator.generateHookOptions(
                currentText,
                workingPost != null ? workingPost.getTopic() : "",
                targetPlatform,
                workingPost != null ? workingPost.getLanguage() : getString(R.string.lang_vi),
                new AIAgentOrchestrator.HookOptionsCallback() {
                    @Override
                    public void onSuccess(java.util.List<PostReviewPolicy.HookOption> options,
                                          boolean usedRealLlm,
                                          String providerName) {
                        if (!isAdded() || binding == null) return;
                        setRewriteLoadingState(false, null);
                        if (!PostReviewPolicy.shouldBindAsyncRewriteToEditor(workingPost, targetPlatform, activePlatform)) {
                            return;
                        }
                        if (options == null || options.size() < 3) {
                            Toast.makeText(getContext(), getString(R.string.f4_hook_options_incomplete), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        baseContentForHookOptions = currentText;
                        bindHookOptionCards(targetPlatform, options, usedRealLlm, providerName);
                    }

                    @Override
                    public void onError(String error) {
                        if (!isAdded() || binding == null) return;
                        setRewriteLoadingState(false, null);
                        Toast.makeText(getContext(), "⚠️ " + error, Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    private void bindHookOptionCards(SocialPlatform targetPlatform,
                                     java.util.List<PostReviewPolicy.HookOption> options,
                                     boolean usedRealLlm,
                                     String providerName) {
        if (binding == null || !isAdded() || options == null || options.size() < 3
                || !PostReviewPolicy.shouldBindAsyncRewriteToEditor(workingPost, targetPlatform, activePlatform)) {
            return;
        }

        final PostReviewPolicy.HookOption optShock = options.get(0);
        final PostReviewPolicy.HookOption optQuestion = options.get(1);
        final PostReviewPolicy.HookOption optData = options.get(2);

        binding.tvHookTextShock.setText(optShock.hookText);
        binding.tvHookTextQuestion.setText(optQuestion.hookText);
        binding.tvHookTextData.setText(optData.hookText);
        highlightSelectedHookCard(-1);
        binding.layoutHookOptionsPanel.setVisibility(View.VISIBLE);

        binding.cardHookOptionShock.setOnClickListener(v -> applySelectedHookOption(targetPlatform, 0, optShock));
        binding.cardHookOptionQuestion.setOnClickListener(v -> applySelectedHookOption(targetPlatform, 1, optQuestion));
        binding.cardHookOptionData.setOnClickListener(v -> applySelectedHookOption(targetPlatform, 2, optData));

        String sourceHint = usedRealLlm
                ? getString(R.string.f4_hook_generated_provider, providerName)
                : getString(R.string.f4_hook_generated_demo);
        Toast.makeText(getContext(), sourceHint, Toast.LENGTH_SHORT).show();
    }

    private void applySelectedHookOption(SocialPlatform targetPlatform, int index, PostReviewPolicy.HookOption option) {
        if (binding == null || !isAdded() || option == null
                || !PostReviewPolicy.shouldBindAsyncRewriteToEditor(workingPost, targetPlatform, activePlatform)) {
            return;
        }
        String currentEditorText = binding.etPostContent.getText() != null
                ? binding.etPostContent.getText().toString()
                : "";
        if (previousTextBeforeRewrite == null) {
            previousTextBeforeRewrite = baseContentForHookOptions != null ? baseContentForHookOptions : currentEditorText;
        }
        binding.btnUndoRewrite.setVisibility(View.VISIBLE);

        String baseSource = baseContentForHookOptions != null ? baseContentForHookOptions : currentEditorText;
        String updated = PostReviewPolicy.applyHookToPost(baseSource, option.hookText, targetPlatform);

        isSyncingText = true;
        binding.etPostContent.setText(updated);
        if (binding.etPostContent.getText() != null) {
            binding.etPostContent.setSelection(binding.etPostContent.getText().length());
        }
        isSyncingText = false;
        saveTextToPlatform(targetPlatform, updated);
        workingPost.setUserApproved(false);
        updateCharCounterAndSafety(updated);
        highlightSelectedHookCard(index);

        String localizedStyle = PostReviewPolicy.getHookStyleLabel(requireContext(), option.styleCode);
        Toast.makeText(getContext(), getString(R.string.f4_hook_applied_toast, localizedStyle), Toast.LENGTH_SHORT).show();
    }

    private void highlightSelectedHookCard(int selectedIndex) {
        if (binding == null || !isAdded()) return;
        int defaultBg = ContextCompat.getColor(requireContext(), R.color.card_bg);
        int activeBg = ContextCompat.getColor(requireContext(), R.color.bg_soft_fill);
        int defaultStroke = ContextCompat.getColor(requireContext(), R.color.card_stroke);
        int activeStroke = ContextCompat.getColor(requireContext(), R.color.primary);

        com.google.android.material.card.MaterialCardView[] cards = {
                binding.cardHookOptionShock,
                binding.cardHookOptionQuestion,
                binding.cardHookOptionData
        };
        for (int i = 0; i < cards.length; i++) {
            boolean active = (i == selectedIndex);
            cards[i].setCardBackgroundColor(active ? activeBg : defaultBg);
            cards[i].setStrokeColor(active ? activeStroke : defaultStroke);
            cards[i].setStrokeWidth(active ? 3 : 2);
        }
    }

    private void triggerRealAiRewrite(String instructionType) {
        if (binding == null || isAiRewriteBusy || isChannelReadOnly(workingPost, activePlatform)) return;

        final SocialPlatform targetPlatform = activePlatform;
        String fullText = binding.etPostContent.getText() != null
                ? binding.etPostContent.getText().toString()
                : "";
        if (fullText.trim().isEmpty()) {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
            return;
        }

        int rawStart = binding.etPostContent.getSelectionStart();
        int rawEnd = binding.etPostContent.getSelectionEnd();
        int selStart = Math.max(0, Math.min(rawStart, rawEnd));
        int selEnd = Math.max(0, Math.max(rawStart, rawEnd));
        boolean hasPartialSelection = (selEnd > selStart)
                && (selEnd <= fullText.length())
                && !PostReviewPolicy.REWRITE_HOOK.equalsIgnoreCase(instructionType)
                && !fullText.substring(selStart, selEnd).trim().isEmpty()
                && !fullText.substring(selStart, selEnd).trim().equals(fullText.trim());

        String selectedSection = hasPartialSelection ? fullText.substring(selStart, selEnd) : null;
        String actionName = PostReviewPolicy.getInstructionDisplayName(requireContext(), instructionType);
        String scopeLabel = hasPartialSelection ? getString(R.string.message_selected_text) : getString(R.string.message_post_5);

        setRewriteLoadingState(true, getString(R.string.create_ai_rewriting_for, actionName, scopeLabel));

        orchestrator.rewriteSection(
                fullText,
                selectedSection,
                instructionType,
                targetPlatform,
                workingPost != null ? workingPost.getLanguage() : getString(R.string.lang_vi),
                new AIAgentOrchestrator.RewriteCallback() {
                    @Override
                    public void onSuccess(String rewrittenText) {
                        onSuccessWithMeta(rewrittenText, true, "AI");
                    }

                    @Override
                    public void onSuccessWithMeta(String rewrittenText, boolean usedRealLlm, String providerName) {
                        if (!isAdded() || binding == null) return;
                        setRewriteLoadingState(false, null);
                        if (!PostReviewPolicy.canApplyAsyncRewriteToChannel(workingPost, targetPlatform)) {
                            return;
                        }

                        String finalUpdated = hasPartialSelection
                                ? PostReviewPolicy.applySectionReplacement(fullText, selStart, selEnd, rewrittenText)
                                : rewrittenText;

                        saveTextToPlatform(targetPlatform, finalUpdated);
                        workingPost.setUserApproved(false);

                        if (PostReviewPolicy.shouldBindAsyncRewriteToEditor(workingPost, targetPlatform, activePlatform)) {
                            previousTextBeforeRewrite = fullText;
                            binding.btnUndoRewrite.setVisibility(View.VISIBLE);

                            isSyncingText = true;
                            binding.etPostContent.setText(finalUpdated);
                            if (binding.etPostContent.getText() != null) {
                                binding.etPostContent.setSelection(binding.etPostContent.getText().length());
                            }
                            isSyncingText = false;
                            updateCharCounterAndSafety(finalUpdated);
                        }

                        String sourceNote = usedRealLlm
                                ? "✨ " + providerName + getString(com.tuankiet.myapplication.R.string.message_applied) + actionName + "\"!"
                                : getString(com.tuankiet.myapplication.R.string.message_applied_2) + actionName + getString(com.tuankiet.myapplication.R.string.message_demo_mode);
                        Toast.makeText(getContext(), sourceNote, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(String error) {
                        if (!isAdded() || binding == null) return;
                        setRewriteLoadingState(false, null);
                        Toast.makeText(getContext(), "⚠️ " + error, Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    private void setRewriteLoadingState(boolean loading, String statusMessage) {
        isAiRewriteBusy = loading;
        if (binding == null) return;
        binding.layoutPreviewAiLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        if (statusMessage != null) {
            binding.tvPreviewAiStatus.setText(statusMessage);
        }
        binding.btnShorten.setEnabled(!loading);
        binding.btnFormal.setEnabled(!loading);
        binding.btnChangeHook.setEnabled(!loading);
        updateActionButtonsForActiveTab();
    }

    // Luồng nút "Sinh lại ảnh" trong màn hình Preview
    private void setupImageRegeneration() {
        binding.btnRegenerateImage.setOnClickListener(v -> {
            if (binding == null || isImageBusy || workingPost == null || isChannelReadOnly(workingPost, activePlatform)) return;

            saveActiveEditorTextToPost();
            String currentContent = binding.etPostContent.getText() != null
                    ? binding.etPostContent.getText().toString()
                    : "";
            int nextVariant = workingPost.getImageVariantIndex() + 1;

            setImageLoadingState(true);
            orchestrator.regeneratePostImage(
                    workingPost.getTopic(),
                    currentContent,
                    activePlatform,
                    workingPost.getImagePrompt(),
                    nextVariant,
                    new java.util.ArrayList<>(workingPost.getImageOptions()),
                    new AIAgentOrchestrator.ImageGenerationCallback() {
                        @Override
                        public void onSuccess(PostIllustrationGenerator.GeneratedIllustration illustration) {
                            if (!isAdded() || binding == null) return;
                            workingPost.setImageUrl(illustration.imageUri);
                            workingPost.setImagePrompt(illustration.imagePrompt);
                            workingPost.setImageOptions(illustration.imageOptions);
                            setImageLoadingState(false);
                            bindWebImageChoices();
                            workingPost.setImageVariantIndex(illustration.variantIndex);

                            binding.tvPreviewImagePrompt.setText(getString(com.tuankiet.myapplication.R.string.message_image_prompt) + illustration.imagePrompt);
                            binding.tvPreviewImageSource.setText(illustration.sourceLabel);

                            PostIllustrationGenerator.loadIntoImageView(
                                    requireContext(), illustration.imageUri, binding.ivPreviewImage, null);

                            String msg = getString(illustration.imageOptions.isEmpty()
                                    ? R.string.web_image_fallback : R.string.web_images_ready);
                            Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
                        }

                        @Override
                        public void onError(String error) {
                            if (!isAdded() || binding == null) return;
                            setImageLoadingState(false);
                            Toast.makeText(getContext(), "⚠️ " + error, Toast.LENGTH_LONG).show();
                        }
                    }
            );
        });
    }

    private void setImageLoadingState(boolean loading) {
        isImageBusy = loading;
        if (binding == null) return;
        binding.overlayPreviewImageLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.btnRegenerateImage.setEnabled(!loading);
        binding.btnRegenerateImage.setText(loading ? getString(com.tuankiet.myapplication.R.string.message_generating) : getString(com.tuankiet.myapplication.R.string.ui_generate_image_again));
        updateActionButtonsForActiveTab();
        WebImageChoices.setEnabled(binding.webImageChoices, !loading && !isChannelReadOnly(workingPost, activePlatform));
    }

    public static boolean shouldSkipPersistOnClose(Post workingPost, @Nullable Post latestDbPost) {
        if (workingPost == null) return true;
        if (latestDbPost == null) return workingPost.getId() > 0;
        if (PostReviewPolicy.isPostReadOnly(latestDbPost)) return true;
        if (Post.STATUS_PUBLISHING.equalsIgnoreCase(latestDbPost.getStatus())) return true;
        if (latestDbPost.isPublishedFacebook() && !workingPost.isPublishedFacebook()) return true;
        return latestDbPost.isPublishedThreads() && !workingPost.isPublishedThreads();
    }

    private void persistWorkingChangesOnClose() {
        if (closeHandled) return;
        closeHandled = true;
        if (workingPost != null && !isPostReadOnly(workingPost)) {
            if (isAdded() && workingPost.getId() > 0) {
                Post latestDb = DatabaseHelper.getInstance(requireContext()).getPostById(workingPost.getId());
                if (shouldSkipPersistOnClose(workingPost, latestDb)) {
                    return;
                }
            }
            if (!isChannelReadOnly(workingPost, activePlatform)) {
                saveActiveEditorTextToPost();
            }
            workingPost.setUserApproved(false);
            if (actionListener != null) {
                actionListener.onPostUpdated(workingPost);
            } else if (isAdded() && workingPost.getId() > 0) {
                DatabaseHelper.getInstance(requireContext()).updatePost(workingPost);
            }
        }
    }

    // Chốt chặn an toàn Human-in-the-loop: chỉ duyệt & bàn giao đăng khi người dùng bấm xác nhận
    private void setupActionButtons() {
        binding.btnDismiss.setOnClickListener(v -> {
            persistWorkingChangesOnClose();
            dismiss();
        });

        binding.btnDeleteDraft.setOnClickListener(v -> {
            if (!isAdded() || workingPost == null || !PostReviewPolicy.canDeletePost(workingPost)) {
                return;
            }
            AppDialogHelper.showConfirmSheet(
                    requireContext(),
                    getString(R.string.f4_delete_draft_confirm_title),
                    getString(R.string.f4_delete_draft_confirm_msg),
                    getString(R.string.f4_btn_delete_draft),
                    getString(R.string.message_cancel),
                    true,
                    () -> {
                        if (!isAdded() || workingPost == null) return;
                        DatabaseHelper db = DatabaseHelper.getInstance(requireContext());
                        Post latestDb = db.getPostById(workingPost.getId());
                        if (latestDb != null && !PostReviewPolicy.canDeletePost(latestDb)) {
                            Toast.makeText(getContext(), getString(R.string.f4_draft_delete_failed_toast), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        boolean deleted = db.deletePost(String.valueOf(workingPost.getId()));
                        if (deleted) {
                            closeHandled = true;
                            Toast.makeText(getContext(), getString(R.string.f4_draft_deleted_toast), Toast.LENGTH_SHORT).show();
                            if (actionListener != null) {
                                actionListener.onPostDeleted(workingPost);
                            }
                            dismiss();
                        } else {
                            Toast.makeText(getContext(), getString(R.string.f4_draft_delete_failed_toast), Toast.LENGTH_SHORT).show();
                        }
                    }
            );
        });

        binding.btnSave.setOnClickListener(v -> {
            if (isChannelReadOnly(workingPost, activePlatform)) {
                String url = resolveOriginalUrlForActivePlatform();
                if (url != null) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception e) {
                        Toast.makeText(getContext(), url, Toast.LENGTH_SHORT).show();
                    }
                }
                if (isReadOnlyMode) {
                    dismiss();
                }
                return;
            }
            saveActiveEditorTextToPost();
            String activeText = binding.etPostContent.getText() != null
                    ? binding.etPostContent.getText().toString()
                    : "";

            // Kiểm tra điều kiện hợp lệ theo giới hạn kênh chưa đăng (Threads <= 500, Facebook <= 63,206)
            boolean fbPending = workingPost.isTargetFacebook() && !workingPost.isPublishedFacebook();
            boolean thPending = workingPost.isTargetThreads() && !workingPost.isPublishedThreads();
            boolean isMultiChannel = fbPending && thPending;
            PostReviewPolicy.PublishGateResult gate;
            if (isMultiChannel) {
                workingPost.setUserApproved(true);
                gate = PostReviewPolicy.evaluatePublishGate(requireContext(), workingPost, true);
                workingPost.setUserApproved(false);
            } else {
                SocialPlatform targetPlatform = thPending && !fbPending
                        ? SocialPlatform.THREADS
                        : (fbPending && !thPending ? SocialPlatform.FACEBOOK : activePlatform);
                String targetText = targetPlatform == SocialPlatform.THREADS
                        ? workingPost.getContentThreads()
                        : workingPost.getContentFacebook();
                if (!workingPost.isTargetFacebook() && !workingPost.isTargetThreads()) {
                    targetPlatform = activePlatform;
                    targetText = activeText;
                }
                gate = PostReviewPolicy.evaluateSingleChannelPublishGate(requireContext(), targetText, targetPlatform, true);
            }

            if (!gate.allowed) {
                String neutralAction = PostReviewPolicy.CODE_THREADS_LIMIT_EXCEEDED.equals(gate.code)
                        ? getString(R.string.message_shorten_with_ai)
                        : null;
                AppDialogHelper.showActionSheet(
                        requireContext(),
                        getString(R.string.message_post_is_not_ready_for_approval),
                        gate.blockReason != null ? gate.blockReason : "",
                        getString(R.string.message_back_to_editing),
                        null,
                        neutralAction,
                        null,
                        null,
                        () -> {
                            for (int i = 0; i < binding.tabPreviewPlatform.getTabCount(); i++) {
                                TabLayout.Tab tab = binding.tabPreviewPlatform.getTabAt(i);
                                if (tab != null && tab.getTag() == SocialPlatform.THREADS) {
                                    tab.select();
                                    break;
                                }
                            }
                            triggerRealAiRewrite(PostReviewPolicy.REWRITE_SHORTER);
                        }
                );
                return;
            }

            StringBuilder confirmMsg = new StringBuilder();
            confirmMsg.append(getString(R.string.message_have_you_reviewed_and_approved_the_content_and_illustration_for_p));
            if (isMultiChannel) {
                PostReviewPolicy.CharCountResult fbCount = PostReviewPolicy.evaluateCharCount(
                        requireContext(), workingPost.getContentFacebook(), SocialPlatform.FACEBOOK);
                PostReviewPolicy.CharCountResult thCount = PostReviewPolicy.evaluateCharCount(
                        requireContext(), workingPost.getContentThreads(), SocialPlatform.THREADS);
                confirmMsg.append(getString(R.string.f4_confirm_channel_line, getString(R.string.channel_facebook), fbCount.formattedCounter));
                confirmMsg.append(getString(R.string.f4_confirm_channel_line, getString(R.string.filter_threads), thCount.formattedCounter));
            } else {
                SocialPlatform targetPlatform = thPending && !fbPending
                        ? SocialPlatform.THREADS
                        : (fbPending && !thPending ? SocialPlatform.FACEBOOK : activePlatform);
                String targetText = targetPlatform == SocialPlatform.THREADS
                        ? workingPost.getContentThreads()
                        : workingPost.getContentFacebook();
                if (!workingPost.isTargetFacebook() && !workingPost.isTargetThreads()) {
                    targetPlatform = activePlatform;
                    targetText = activeText;
                }
                PostReviewPolicy.CharCountResult countInfo = PostReviewPolicy.evaluateCharCount(requireContext(), targetText, targetPlatform);
                confirmMsg.append(getString(R.string.message_approved_channel)).append(targetPlatform.getDisplayName()).append("\n");
                confirmMsg.append(getString(R.string.message_length)).append(countInfo.formattedCounter).append("\n");
            }
            confirmMsg.append(getString(R.string.message_illustration))
                    .append(workingPost.getImageUrl() != null && !workingPost.getImageUrl().isEmpty()
                            ? getString(R.string.message_ready_concept) + (workingPost.getImageVariantIndex() + 1) + ")"
                            : getString(R.string.message_no_image_attached))
                    .append("\n");

            if (gate.hasSafetyWarning && gate.safetyWarningMessage != null) {
                confirmMsg.append("\n").append(gate.safetyWarningMessage);
            }

            AppDialogHelper.showConfirmSheet(
                    requireContext(),
                    getString(R.string.message_confirm_post_approval),
                    confirmMsg.toString().trim(),
                    getString(R.string.message_confirm_approval),
                    getString(R.string.message_review_again),
                    false,
                    () -> {
                        closeHandled = true;
                        workingPost.setUserApproved(true);
                        if (actionListener != null) {
                            actionListener.onPostUpdated(workingPost);
                            actionListener.onApprovedForPublish(workingPost, activePlatform);
                        } else {
                            Toast.makeText(getContext(), getString(R.string.message_post_approved_and_saved), Toast.LENGTH_SHORT).show();
                        }
                        dismiss();
                    }
            );
        });
    }

    private void saveActiveEditorTextToPost() {
        if (binding == null || workingPost == null) return;
        String currentText = binding.etPostContent.getText() != null
                ? binding.etPostContent.getText().toString()
                : "";
        saveTextToPlatform(currentText);
    }

    private void saveTextToPlatform(String text) {
        saveTextToPlatform(activePlatform, text);
    }

    private void saveTextToPlatform(SocialPlatform platform, String text) {
        if (workingPost == null || platform == null || isChannelReadOnly(workingPost, platform)) return;
        if (platform == SocialPlatform.THREADS) {
            workingPost.setContentThreads(text);
        } else {
            workingPost.setContentFacebook(text);
        }
    }

    @Override
    public void onDestroyView() {
        if (orchestrator != null) orchestrator.shutdown();
        super.onDestroyView();
        binding = null;
    }
}
