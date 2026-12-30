package com.tuankiet.myapplication.ui.create;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.tabs.TabLayout;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.agent.PostReviewPolicy;
import com.tuankiet.myapplication.databinding.FragmentCreatePostBinding;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.ui.preview.PreviewDialogFragment;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;

public class CreatePostFragment extends Fragment {

    private FragmentCreatePostBinding binding;
    private AIAgentOrchestrator orchestrator;
    private Post currentPost;
    private int currentStep = 1;
    private int imageRequestVersion;
    private static final String STATE_POST = "create_review_post";
    private static final String STATE_STEP = "create_review_step";
    private static final String STATE_PLATFORM = "create_review_platform";
    private int currentReviewPlatform = 0; // 0: Facebook, 1: Threads
    private boolean isViewingFacebookTab = true;
    private boolean isSyncingReviewEditor = false;
    private boolean isRewriteBusy = false;
    private boolean isImageRegenBusy = false;
    private String previousReviewTextBeforeRewrite = null;

    private String streamFbContent = "";
    private String streamThreadsContent = "";
    private int currentImageStyleIndex = 0;

    private static final int FB_CHAR_LIMIT = PostReviewPolicy.FACEBOOK_CHAR_LIMIT;
    private static final int THREADS_CHAR_LIMIT = PostReviewPolicy.THREADS_CHAR_LIMIT;
    private static final int LI_CHAR_LIMIT = PostReviewPolicy.LINKEDIN_CHAR_LIMIT;
    private com.google.android.material.bottomsheet.BottomSheetDialog activePublishProgressDialog;
    private androidx.appcompat.app.AlertDialog activeHookPickerDialog;
    private androidx.lifecycle.LiveData<java.util.List<androidx.work.WorkInfo>> activePublishWorkLiveData;
    private androidx.lifecycle.Observer<java.util.List<androidx.work.WorkInfo>> activePublishWorkObserver;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentCreatePostBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        orchestrator = new AIAgentOrchestrator(requireContext());
        isImageRegenBusy = false;
        isRewriteBusy = false;
        if (savedInstanceState != null) {
            currentPost = (Post) savedInstanceState.getSerializable(STATE_POST);
            currentReviewPlatform = savedInstanceState.getInt(STATE_PLATFORM, 0);
        }

        setupStep1();
        setupStep2();
        setupStep3();

        if (binding.btnOpenAgentLogs != null) {
            binding.btnOpenAgentLogs.setOnClickListener(v ->
                    com.tuankiet.myapplication.ui.logs.AgentLogsBottomSheet.show(getParentFragmentManager()));
        }

        binding.tvStepLabel1.setOnClickListener(v -> {
            if (currentStep == 2) {
                requestCancelAiGeneration();
            } else if (currentStep == 3 && currentPost != null) {
                requestLeaveReviewStep();
            } else {
                goToStep(1);
            }
        });
        binding.tvStepLabel3.setOnClickListener(v -> {
            if (currentPost != null && currentStep != 2) {
                bindReviewData(currentPost);
                goToStep(3);
            }
        });

        goToStep(1);
        if (savedInstanceState != null) isSyncingReviewEditor = true;
    }

    private boolean isChannelRetryInStep2 = false;

    public int getCurrentStep() {
        return currentStep;
    }

    public void requestCancelAiGeneration() {
        if (!isAdded() || getContext() == null) return;
        com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(
                requireContext(),
                getString(R.string.create_cancel_ai_title),
                getString(R.string.create_cancel_ai_message),
                getString(R.string.create_cancel_ai_confirm),
                getString(R.string.create_keep_waiting),
                true,
                () -> {
                    if (!isAdded() || currentStep != 2) return;
                    if (orchestrator != null) orchestrator.cancel();
                    Toast.makeText(getContext(), getString(R.string.message_generation_cancelled), Toast.LENGTH_SHORT).show();
                    int targetStep = (isChannelRetryInStep2 && currentPost != null) ? 3 : 1;
                    isChannelRetryInStep2 = false;
                    goToStep(targetStep);
                }
        );
    }

    public void requestLeaveReviewStep() {
        if (!isAdded() || getContext() == null) return;
        if (currentPost == null) {
            goToStep(1);
            return;
        }
        com.tuankiet.myapplication.util.AppDialogHelper.showActionSheet(
                requireContext(),
                getString(R.string.create_leave_review_title),
                getString(R.string.create_leave_review_message),
                getString(R.string.ui_save_draft),
                getString(R.string.create_discard_post),
                getString(R.string.create_keep_editing),
                () -> {
                    if (!isAdded() || currentPost == null) return;
                    currentPost.setStatus(Post.STATUS_DRAFT);
                    currentPost.setUserApproved(false);
                    MockDataRepository.getInstance(requireContext()).updatePost(currentPost);
                    Toast.makeText(getContext(), getString(R.string.message_offline_draft_saved), Toast.LENGTH_SHORT).show();
                    resetFormAfterPublish();
                },
                this::resetFormAfterPublish,
                null
        );
    }

    public static int resolveRestoredStep(int savedStep, boolean hasCurrentPost) {
        return (savedStep == 3 && hasCurrentPost) ? 3 : 1;
    }

    public static boolean shouldShowChannelTab(Post post, int tabIndex) {
        if (post == null) return true;
        if (tabIndex == 0) return post.isTargetFacebook();
        if (tabIndex == 1) return post.isTargetThreads();
        return false;
    }

    public static String resolveChannelPublishContent(Post post, SocialPlatform targetPlatform) {
        if (post == null || targetPlatform == null) return "";
        if (targetPlatform == SocialPlatform.FACEBOOK) {
            if (!post.isTargetFacebook()) return "";
            return post.getContentFacebook() != null ? post.getContentFacebook().trim() : "";
        }
        if (targetPlatform == SocialPlatform.THREADS) {
            if (!post.isTargetThreads()) return "";
            return post.getContentThreads() != null ? post.getContentThreads().trim() : "";
        }
        return "";
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putSerializable(STATE_POST, currentPost);
        outState.putInt(STATE_STEP, currentStep);
        outState.putInt(STATE_PLATFORM, currentReviewPlatform);
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle state) {
        super.onViewStateRestored(state);
        isSyncingReviewEditor = false;
        if (state != null) {
            int restoredStep = resolveRestoredStep(state.getInt(STATE_STEP, 1), currentPost != null);
            if (restoredStep == 3 && currentPost != null) {
                int platform = state.getInt(STATE_PLATFORM, 0);
                bindReviewData(currentPost);
                if (shouldShowChannelTab(currentPost, platform)) {
                    currentReviewPlatform = platform;
                    isViewingFacebookTab = platform == 0;
                    if (binding.tabPlatformReview.getTabAt(platform) != null)
                        binding.tabPlatformReview.getTabAt(platform).select();
                    updateReviewTabContent();
                }
                goToStep(3);
                Fragment existing = getParentFragmentManager().findFragmentByTag("PreviewDialogFragment");
                if (existing instanceof PreviewDialogFragment) attachPreviewActions((PreviewDialogFragment) existing);
            } else {
                goToStep(1);
            }
        }
    }

    private void goToStep(int step) {
        if (binding == null) return;
        currentStep = step;

        // Container visibility
        binding.containerStep1.setVisibility(step == 1 ? View.VISIBLE : View.GONE);
        binding.containerStep2.setVisibility(step == 2 ? View.VISIBLE : View.GONE);
        binding.containerStep3.setVisibility(step == 3 ? View.VISIBLE : View.GONE);

        // Stepper Visuals (Segmented Pill Tabs matching design reference)
        int activeColor = getResources().getColor(R.color.primary);
        int textInactive = getResources().getColor(R.color.text_muted);

        if (binding.tvStepCounter != null) {
            binding.tvStepCounter.setText(getString(com.tuankiet.myapplication.R.string.message_step) + step + "/3");
        }
        applyPillTab(binding.tvStepLabel1, step == 1, activeColor, textInactive);
        applyPillTab(binding.tvStepLabel2, step == 2, activeColor, textInactive);
        applyPillTab(binding.tvStepLabel3, step == 3, activeColor, textInactive);
    }

    private void applyPillTab(android.widget.TextView tab, boolean active, int activeColor, int textInactive) {
        if (active) {
            tab.setBackgroundResource(R.drawable.bg_soft_pill);
            tab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(activeColor));
            tab.setTextColor(android.graphics.Color.WHITE);
        } else {
            tab.setBackground(null);
            tab.setBackgroundTintList(null);
            tab.setTextColor(textInactive);
        }
    }

    // --- STEP 1: NHẬP LIỆU ---
    private void setupStep1() {
        binding.chipSuggest1.setOnClickListener(v -> {
            binding.etTopic.setText(getString(com.tuankiet.myapplication.R.string.message_5_ai_trends_shaping_2026));
            if (binding.tilTopic != null) binding.tilTopic.setError(null);
        });
        binding.chipSuggest2.setOnClickListener(v -> {
            binding.etTopic.setText(getString(com.tuankiet.myapplication.R.string.message_why_on_device_ai_is_the_future_for_android_developers));
            if (binding.tilTopic != null) binding.tilTopic.setError(null);
        });
        binding.chipSuggest3.setOnClickListener(v -> {
            binding.etTopic.setText(getString(com.tuankiet.myapplication.R.string.message_using_ai_agents_to_automate_social_media));
            if (binding.tilTopic != null) binding.tilTopic.setError(null);
        });

        // Clear error as user types
        binding.etTopic.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (binding.tilTopic != null && binding.tilTopic.getError() != null) {
                    binding.tilTopic.setError(null);
                }
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        binding.btnStartGenerate.setOnClickListener(v -> {
            String topic = binding.etTopic.getText() != null ? binding.etTopic.getText().toString().trim() : "";
            if (topic.isEmpty()) {
                if (binding.tilTopic != null) {
                    binding.tilTopic.setError(getString(com.tuankiet.myapplication.R.string.message_please_enter_a_post_topic_2));
                }
                binding.etTopic.requestFocus();
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_a_post_topic), Toast.LENGTH_SHORT).show();
                return;
            } else {
                if (binding.tilTopic != null) binding.tilTopic.setError(null);
            }

            boolean targetFb = binding.cbFacebook.isChecked();
            boolean targetThreads = binding.cbThreads.isChecked();
            if (!targetFb && !targetThreads) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_select_at_least_one_channel), Toast.LENGTH_SHORT).show();
                return;
            }

            String tone = getString(R.string.tone_expert);
            if (binding.chipToneHumorous.isChecked()) {
                tone = getString(R.string.tone_humorous);
            } else if (binding.chipToneFriendly.isChecked()) {
                tone = getString(R.string.tone_friendly);
            }

            String language = (binding.chipLangEn != null && binding.chipLangEn.isChecked())
                    ? "English" : "Tiếng Việt";

            String goal = getString(R.string.ui_goal_engagement);
            if (binding.chipGoalKnowledge != null && binding.chipGoalKnowledge.isChecked()) {
                goal = getString(R.string.ui_goal_knowledge);
            } else if (binding.chipGoalSales != null && binding.chipGoalSales.isChecked()) {
                goal = getString(R.string.ui_goal_sales);
            }

            String targetAudience = getString(R.string.ui_audience_tech);
            if (binding.chipAudienceStudents != null && binding.chipAudienceStudents.isChecked()) {
                targetAudience = getString(R.string.ui_audience_students);
            } else if (binding.chipAudienceBusiness != null && binding.chipAudienceBusiness.isChecked()) {
                targetAudience = getString(R.string.ui_audience_business);
            }

            startPipeline(topic, tone, language, goal, targetAudience, targetFb, targetThreads, false);
        });
    }

    // --- STEP 2: AI PIPELINE & STREAMING ---
    private void setupStep2() {
        binding.btnCancelPipeline.setOnClickListener(v -> requestCancelAiGeneration());
    }

    private void renderStreamBuffer() {
        if (binding == null) return;
        StringBuilder sb = new StringBuilder();
        if (!streamFbContent.isEmpty()) {
            sb.append(getString(com.tuankiet.myapplication.R.string.message_facebook_creating_content_n_n))
              .append(streamFbContent)
              .append("\n\n");
        }
        if (!streamThreadsContent.isEmpty()) {
            if (!streamFbContent.isEmpty()) {
                sb.append("────────────────────────────────────────\n\n");
            }
            sb.append(getString(com.tuankiet.myapplication.R.string.message_threads_optimizing_for_500_characters_n_n))
              .append(streamThreadsContent)
              .append("\n");
        }
        binding.tvLiveStreamOutput.setText(sb.toString());
        binding.scrollStream.post(() -> {
            if (binding != null) binding.scrollStream.fullScroll(View.FOCUS_DOWN);
        });
    }

    private void startPipeline(String topic, String tone, String language, String goal, String targetAudience, boolean targetFb, boolean targetThreads, boolean targetLi) {
        goToStep(2);
        streamFbContent = "";
        streamThreadsContent = "";
        binding.pbPipeline.setProgress(16);
        binding.tvLiveStreamOutput.setText(
                getString(com.tuankiet.myapplication.R.string.message_starting_ai_generation_nlanguage)
                        + language + "\n"
                        + getString(com.tuankiet.myapplication.R.string.message_brief_stream_summary, goal, targetAudience, language)
                        + "\n"
        );

        orchestrator.generatePost(topic, tone, language, goal, targetAudience, targetFb, targetThreads, targetLi, new AIAgentOrchestrator.AgentCallback() {
            @Override
            public void onStepChanged(int stepIndex, String stepTitle, String agentName) {
                onStepChanged(stepIndex, 6, stepTitle, agentName);
            }

            @Override
            public void onStepChanged(int stepIndex, int totalSteps, String stepTitle, String agentName) {
                if (binding == null) return;
                binding.tvCurrentAgent.setText(agentName);
                if (binding.tvStepCounterBadge != null) {
                    binding.tvStepCounterBadge.setText(getString(com.tuankiet.myapplication.R.string.message_step) + stepIndex + "/" + totalSteps);
                }
                binding.tvPipelineStatus.setText(stepTitle);
                int percent = (stepIndex * 100) / totalSteps;
                binding.pbPipeline.setProgress(percent);
            }

            @Override
            public void onStreamFacebookChunk(String fullCurrentText) {
                if (binding == null) return;
                streamFbContent = fullCurrentText;
                renderStreamBuffer();
            }

            @Override
            public void onStreamThreadsChunk(String fullCurrentText) {
                if (binding == null) return;
                streamThreadsContent = fullCurrentText;
                renderStreamBuffer();
            }

            @Override
            public void onStreamLinkedInChunk(String fullCurrentText) {
                // Deprecated channel kept in interface for compatibility
            }

            @Override
            public void onCompleted(Post post) {
                if (binding == null) return;
                currentPost = post;
                bindReviewData(post);
                goToStep(3);
            }

            @Override
            public void onError(String message) {
                if (binding == null) return;
                Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
                goToStep(1);
            }
        });
    }

    // --- STEP 3: DUYỆT & ĐĂNG BÀI ---
    private void setupStep3() {
        binding.tabPlatformReview.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                currentReviewPlatform = tab.getPosition();
                isViewingFacebookTab = (currentReviewPlatform == 0);
                previousReviewTextBeforeRewrite = null;
                binding.btnUndoRewrite.setVisibility(View.GONE);
                updateReviewTabContent();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });

        binding.etReviewContent.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (isSyncingReviewEditor || binding == null) return;
                String currentText = s != null ? s.toString() : "";
                updateCharCounterAndSafety(currentText);

                // Keep edited text in currentPost & require fresh explicit approval after edits
                if (currentPost != null) {
                    currentPost.setUserApproved(false);
                    if (currentReviewPlatform == 0) {
                        currentPost.setContentFacebook(currentText);
                    } else if (currentReviewPlatform == 1) {
                        currentPost.setContentThreads(currentText);
                    } else {
                        currentPost.setContentLinkedIn(currentText);
                    }
                }
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        // Quick AI Rewrite Assistant Listeners (Connected to REAL LLM API)
        binding.btnRewriteShorter.setOnClickListener(v -> performRealAiRewrite(PostReviewPolicy.REWRITE_SHORTER));
        binding.btnRewriteFormal.setOnClickListener(v -> performRealAiRewrite(PostReviewPolicy.REWRITE_FORMAL));
        binding.btnRewriteHook.setOnClickListener(v -> triggerStep3HookOptions());

        binding.btnUndoRewrite.setOnClickListener(v -> {
            if (previousReviewTextBeforeRewrite != null && binding != null) {
                binding.etReviewContent.setText(previousReviewTextBeforeRewrite);
                binding.etReviewContent.setSelection(binding.etReviewContent.getText().length());
                previousReviewTextBeforeRewrite = null;
                binding.btnUndoRewrite.setVisibility(View.GONE);
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_previous_version_restored), Toast.LENGTH_SHORT).show();
            }
        });

        // Visual Agent: Sinh lại ảnh minh họa mới ngay tại màn hình Review
        binding.btnRegenerateImage.setOnClickListener(v -> triggerRegenerateImage());

        // Mở màn hình Preview đầy đủ (PreviewDialogFragment) và đồng bộ ngược lại Step 3
        binding.btnOpenPreviewDialog.setOnClickListener(v -> {
            if (currentPost == null) return;
            PreviewDialogFragment dialog = PreviewDialogFragment.newInstance(currentPost, getActiveReviewPlatform());
            attachPreviewActions(dialog);
            dialog.show(getParentFragmentManager(), "PreviewDialogFragment");
        });

        binding.btnRetryCurrentChannel.setOnClickListener(v -> {
            if (currentPost == null || isRewriteBusy) return;
            isChannelRetryInStep2 = true;
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_requesting_a_rewrite), Toast.LENGTH_SHORT).show();
            goToStep(2);
            streamFbContent = "";
            streamThreadsContent = "";
            orchestrator.retryChannel(currentPost, currentReviewPlatform, new AIAgentOrchestrator.AgentCallback() {
                @Override
                public void onStepChanged(int stepIndex, String stepTitle, String agentName) {
                    onStepChanged(stepIndex, 6, stepTitle, agentName);
                }

                @Override
                public void onStepChanged(int stepIndex, int totalSteps, String stepTitle, String agentName) {
                    if (binding == null) return;
                    binding.tvCurrentAgent.setText(agentName);
                    if (binding.tvStepCounterBadge != null) {
                        binding.tvStepCounterBadge.setText(getString(com.tuankiet.myapplication.R.string.message_step) + stepIndex + "/" + totalSteps);
                    }
                    binding.tvPipelineStatus.setText(stepTitle);
                    int percent = (stepIndex * 100) / totalSteps;
                    binding.pbPipeline.setProgress(percent);
                }

                @Override
                public void onStreamFacebookChunk(String fullCurrentText) {
                    if (binding == null) return;
                    streamFbContent = fullCurrentText;
                    renderStreamBuffer();
                }

                @Override
                public void onStreamThreadsChunk(String fullCurrentText) {
                    if (binding == null) return;
                    streamThreadsContent = fullCurrentText;
                    renderStreamBuffer();
                }

                @Override
                public void onStreamLinkedInChunk(String fullCurrentText) {
                    // Deprecated channel kept in interface for compatibility
                }

                @Override
                public void onCompleted(Post post) {
                    isChannelRetryInStep2 = false;
                    if (binding == null) return;
                    currentPost = post;
                    bindReviewData(post);
                    goToStep(3);
                }

                @Override
                public void onError(String message) {
                    isChannelRetryInStep2 = false;
                    if (binding == null) return;
                    Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
                    goToStep(3);
                }
            });
        });

        binding.btnRemoveImage.setOnClickListener(v -> {
            if (currentPost == null) return;
            currentPost.setImageUrl("");
            currentPost.setUserApproved(false);
            bindReviewImage(currentPost, null);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_attachment_removed), Toast.LENGTH_SHORT).show();
        });

        binding.btnRestoreImage.setOnClickListener(v -> triggerRegenerateImage());

        // ĐĂNG THẬT LÊN CÁC APP TRÊN MÁY (BottomSheet chuyên nghiệp, tự tách nội dung đúng kênh)
        binding.btnShareToRealApp.setOnClickListener(v -> {
            if (currentPost == null) return;
            String fbContent = resolveChannelPublishContent(currentPost, SocialPlatform.FACEBOOK);
            String threadsContent = resolveChannelPublishContent(currentPost, SocialPlatform.THREADS);

            if (fbContent.isEmpty() && threadsContent.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
                return;
            }

            com.google.android.material.bottomsheet.BottomSheetDialog sheetDialog =
                    new com.google.android.material.bottomsheet.BottomSheetDialog(requireContext());
            com.tuankiet.myapplication.databinding.DialogPublishOptionsBinding sheetBinding =
                    com.tuankiet.myapplication.databinding.DialogPublishOptionsBinding.inflate(getLayoutInflater());
            sheetDialog.setContentView(sheetBinding.getRoot());

            boolean showThreads = currentPost.isTargetThreads() && !threadsContent.isEmpty();
            boolean showFb = currentPost.isTargetFacebook() && !fbContent.isEmpty();

            sheetBinding.cardOptThreadsApi.setVisibility(showThreads ? View.VISIBLE : View.GONE);
            sheetBinding.cardOptOpenThreads.setVisibility(showThreads ? View.VISIBLE : View.GONE);
            sheetBinding.cardOptFacebookApi.setVisibility(showFb ? View.VISIBLE : View.GONE);
            sheetBinding.cardOptOpenFacebook.setVisibility(showFb ? View.VISIBLE : View.GONE);

            sheetBinding.cardOptThreadsApi.setOnClickListener(opt -> {
                sheetDialog.dismiss();
                confirmSingleChannelApiPublish(threadsContent, SocialPlatform.THREADS,
                        () -> openThreadsPublishDialog(threadsContent));
            });

            sheetBinding.cardOptFacebookApi.setOnClickListener(opt -> {
                sheetDialog.dismiss();
                confirmSingleChannelApiPublish(fbContent, SocialPlatform.FACEBOOK,
                        () -> openMetaGraphPublishDialog(fbContent));
            });

            sheetBinding.cardOptOpenThreads.setOnClickListener(opt -> {
                sheetDialog.dismiss();
                Post targetPost = currentPost;
                markPostHandedOff();
                com.tuankiet.myapplication.util.RealSocialPublisher.shareToThreads(requireActivity(), threadsContent);
                if (targetPost == null || !targetPost.isTargetFacebook() || targetPost.isPublishedFacebook()) {
                    resetFormAfterPublish();
                }
            });

            sheetBinding.cardOptOpenFacebook.setOnClickListener(opt -> {
                sheetDialog.dismiss();
                Post targetPost = currentPost;
                markPostHandedOff();
                com.tuankiet.myapplication.util.RealSocialPublisher.shareToRealApp(
                        requireActivity(), SocialPlatform.FACEBOOK, fbContent);
                if (targetPost == null || !targetPost.isTargetThreads() || targetPost.isPublishedThreads()) {
                    resetFormAfterPublish();
                }
            });

            sheetBinding.btnOptShareSystem.setOnClickListener(opt -> {
                sheetDialog.dismiss();
                String shareText = binding.etReviewContent.getText() != null
                        ? binding.etReviewContent.getText().toString().trim() : "";
                if (shareText.isEmpty()) {
                    shareText = !fbContent.isEmpty() ? fbContent : threadsContent;
                }
                markPostHandedOff();
                Intent shareIntent = new Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, shareText);
                startActivity(Intent.createChooser(shareIntent, getString(com.tuankiet.myapplication.R.string.message_share_socialai_post_to)));
                resetFormAfterPublish();
            });
            sheetBinding.btnClosePublishOptions.setOnClickListener(opt -> sheetDialog.dismiss());

            sheetDialog.show();
        });

        // ĐĂNG TỰ ĐỘNG QUA META GRAPH API (Nút cấu hình nhanh)
        binding.btnPublishMetaApi.setOnClickListener(v -> {
            if (currentPost == null) return;
            String fbContent = resolveChannelPublishContent(currentPost, SocialPlatform.FACEBOOK);
            if (fbContent.isEmpty()) {
                Toast.makeText(getContext(), getString(R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
                return;
            }
            confirmSingleChannelApiPublish(fbContent, SocialPlatform.FACEBOOK,
                    () -> openMetaGraphPublishDialog(fbContent));
        });

        if (binding.btnDiscardOrBackStep3 != null) {
            binding.btnDiscardOrBackStep3.setOnClickListener(v -> requestLeaveReviewStep());
        }

        // Save Draft (Giữ nháp offline — KHÔNG đăng bài)
        binding.btnSaveDraft.setOnClickListener(v -> {
            if (currentPost != null) {
                currentPost.setStatus(Post.STATUS_DRAFT);
                currentPost.setUserApproved(false);
                MockDataRepository.getInstance(requireContext()).updatePost(currentPost);
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_offline_draft_saved), Toast.LENGTH_LONG).show();
                resetFormAfterPublish();
                if (getActivity() instanceof MainActivity) {
                    ((MainActivity) getActivity()).navigateToTab(R.id.nav_home);
                }
            }
        });

        // Publish Now (CHỐT CHẶN AN TOÀN HUMAN-IN-THE-LOOP: bắt buộc xác nhận duyệt trước khi đăng)
        binding.btnPublishNow.setOnClickListener(v -> {
            if (currentPost == null) return;
            requestHumanApprovalBeforePublish();
        });
    }

    private void confirmSingleChannelApiPublish(String content, SocialPlatform platform, Runnable onApproved) {
        if (!isAdded() || getContext() == null) return;
        PostReviewPolicy.PublishGateResult gate = PostReviewPolicy.evaluateSingleChannelPublishGate(
                requireContext(), content, platform, true
        );
        if (!gate.allowed) {
            showPublishBlockedDialog(gate);
            return;
        }
        PostReviewPolicy.SafetyCheckResult safety = PostReviewPolicy.checkPostSafety(requireContext(), content);
        StringBuilder msg = new StringBuilder(getString(R.string.create_confirm_single_publish_msg, platform.getShortName()));
        if (safety.hasWarning && safety.warningMessage != null && !safety.warningMessage.trim().isEmpty()) {
            msg.append("\n\n⚠️ ").append(safety.warningMessage);
        }
        com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(
                requireContext(),
                getString(R.string.create_confirm_single_publish_title, platform.getShortName()),
                msg.toString(),
                getString(R.string.ui_approve_and_publish),
                getString(R.string.message_cancel),
                gate.hasSafetyWarning,
                onApproved
        );
    }

    private void markPostHandedOff() {
        if (currentPost == null || getContext() == null) return;
        currentPost.setStatus(Post.STATUS_HANDED_OFF);
        MockDataRepository.getInstance(requireContext()).updatePost(currentPost);
    }

    private SocialPlatform getActiveReviewPlatform() {
        if (currentReviewPlatform == 1) return SocialPlatform.THREADS;
        return SocialPlatform.FACEBOOK;
    }

    private void updateCharCounterAndSafety(String content) {
        if (binding == null || !isAdded()) return;
        SocialPlatform platform = getActiveReviewPlatform();
        PostReviewPolicy.CharCountResult countResult = PostReviewPolicy.evaluateCharCount(requireContext(), content, platform);
        binding.tvCharCounter.setText(countResult.formattedCounter);

        if (countResult.isOverLimit) {
            binding.tvCharCounter.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_red));
        } else if (countResult.isNearLimit) {
            binding.tvCharCounter.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_amber));
        } else {
            binding.tvCharCounter.setTextColor(Color.parseColor("#64748B"));
        }

        PostReviewPolicy.SafetyCheckResult safety = PostReviewPolicy.checkPostSafety(requireContext(), content);
        if (safety.hasWarning && safety.warningMessage != null && !safety.warningMessage.trim().isEmpty()) {
            binding.cardContentWarning.setVisibility(View.VISIBLE);
            binding.tvContentWarningText.setText(safety.warningMessage);
            boolean isDanger = safety.isHighRisk();
            binding.cardContentWarning.setCardBackgroundColor(
                    ContextCompat.getColor(requireContext(), isDanger ? R.color.status_red_bg : R.color.status_amber_bg)
            );
            binding.cardContentWarning.setStrokeColor(
                    ContextCompat.getColor(requireContext(), isDanger ? R.color.status_red : R.color.status_amber)
            );
            binding.tvContentWarningText.setTextColor(
                    ContextCompat.getColor(requireContext(), isDanger ? R.color.status_red : R.color.status_amber)
            );
        } else {
            binding.cardContentWarning.setVisibility(View.GONE);
        }
    }

    private void triggerStep3HookOptions() {
        if (binding == null || !isAdded() || isRewriteBusy) return;
        final String fullText = binding.etReviewContent.getText() != null
                ? binding.etReviewContent.getText().toString()
                : "";
        if (fullText.trim().isEmpty()) {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
            return;
        }
        final SocialPlatform targetPlatform = getActiveReviewPlatform();
        final Post requestedPost = currentPost;
        setReviewRewriteLoading(true, getString(R.string.f4_hook_generating_status));
        orchestrator.generateHookOptions(
                fullText,
                currentPost != null ? currentPost.getTopic() : "",
                targetPlatform,
                currentPost != null ? currentPost.getLanguage() : getString(R.string.lang_vi),
                new AIAgentOrchestrator.HookOptionsCallback() {
                    @Override
                    public void onSuccess(java.util.List<PostReviewPolicy.HookOption> options,
                                          boolean usedRealLlm,
                                          String providerName) {
                        if (!isAdded() || binding == null || currentPost != requestedPost) return;
                        setReviewRewriteLoading(false, null);
                        if (isHidden() || !isResumed() || currentStep != 3) return;
                        if (options == null || options.size() < 3) {
                            Toast.makeText(getContext(), getString(R.string.f4_hook_options_incomplete), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showStep3HookPickerSheet(requestedPost, fullText, targetPlatform, options);
                    }

                    @Override
                    public void onError(String errorMessage) {
                        if (!isAdded() || binding == null || currentPost != requestedPost) return;
                        setReviewRewriteLoading(false, null);
                        if (isHidden() || currentStep != 3) return;
                        Toast.makeText(getContext(),
                                errorMessage != null ? "⚠️ " + errorMessage : getString(R.string.f4_hook_options_incomplete),
                                Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    private void showStep3HookPickerSheet(Post requestedPost,
                                          String baseText,
                                          SocialPlatform targetPlatform,
                                          java.util.List<PostReviewPolicy.HookOption> options) {
        if (!isAdded() || binding == null || currentStep != 3 || currentPost != requestedPost) return;
        if (activeHookPickerDialog != null && activeHookPickerDialog.isShowing()) {
            activeHookPickerDialog.dismiss();
        }
        String[] labels = new String[options.size()];
        for (int i = 0; i < options.size(); i++) {
            PostReviewPolicy.HookOption opt = options.get(i);
            String styleLabel = PostReviewPolicy.getHookStyleLabel(requireContext(), opt.styleCode);
            labels[i] = styleLabel + "\n" + opt.hookText;
        }
        androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.ui_change_opening_hook))
                .setItems(labels, (d, which) -> {
                    if (!isAdded() || binding == null || currentStep != 3 || currentPost != requestedPost
                            || which < 0 || which >= options.size()) return;
                    PostReviewPolicy.HookOption chosen = options.get(which);
                    String updated = PostReviewPolicy.applyHookToPost(baseText, chosen.hookText, targetPlatform);
                    if (currentPost != null) {
                        currentPost.setUserApproved(false);
                        if (targetPlatform == SocialPlatform.THREADS) {
                            currentPost.setContentThreads(updated);
                        } else {
                            currentPost.setContentFacebook(updated);
                        }
                    }
                    if (getActiveReviewPlatform() == targetPlatform) {
                        previousReviewTextBeforeRewrite = baseText;
                        binding.btnUndoRewrite.setVisibility(View.VISIBLE);
                        binding.etReviewContent.setText(updated);
                        if (binding.etReviewContent.getText() != null) {
                            binding.etReviewContent.setSelection(binding.etReviewContent.getText().length());
                        }
                        updateCharCounterAndSafety(updated);
                    }
                    String styleLabel = PostReviewPolicy.getHookStyleLabel(requireContext(), chosen.styleCode);
                    Toast.makeText(getContext(), getString(R.string.f4_hook_applied_toast, styleLabel), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(getString(R.string.message_cancel), null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeHookPickerDialog == dialog) {
                activeHookPickerDialog = null;
            }
        });
        activeHookPickerDialog = dialog;
        dialog.show();
    }

    private void performRealAiRewrite(String instructionType) {
        if (binding == null || isRewriteBusy) return;

        String fullText = binding.etReviewContent.getText() != null
                ? binding.etReviewContent.getText().toString()
                : "";
        if (fullText.trim().isEmpty()) {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_the_post_is_empty), Toast.LENGTH_SHORT).show();
            return;
        }

        int rawStart = binding.etReviewContent.getSelectionStart();
        int rawEnd = binding.etReviewContent.getSelectionEnd();
        int selStart = Math.max(0, Math.min(rawStart, rawEnd));
        int selEnd = Math.max(0, Math.max(rawStart, rawEnd));
        boolean hasPartialSelection = (selEnd > selStart)
                && (selEnd <= fullText.length())
                && !PostReviewPolicy.REWRITE_HOOK.equalsIgnoreCase(instructionType)
                && !fullText.substring(selStart, selEnd).trim().isEmpty()
                && !fullText.substring(selStart, selEnd).trim().equals(fullText.trim());

        String selectedSection = hasPartialSelection ? fullText.substring(selStart, selEnd) : null;
        SocialPlatform activePlatform = getActiveReviewPlatform();
        String actionName = PostReviewPolicy.getInstructionDisplayName(instructionType);
        String scopeLabel = hasPartialSelection ? getString(com.tuankiet.myapplication.R.string.message_selected_text) : getString(com.tuankiet.myapplication.R.string.message_post_3) + activePlatform.getShortName() + ")";

        setReviewRewriteLoading(true, getString(R.string.create_ai_rewriting_for, actionName, scopeLabel));

        final Post requestedPost = currentPost;
        orchestrator.rewriteSection(
                fullText,
                selectedSection,
                instructionType,
                activePlatform,
                currentPost != null ? currentPost.getLanguage() : "Tiếng Việt",
                new AIAgentOrchestrator.RewriteCallback() {
                    @Override
                    public void onSuccess(String rewrittenText) {
                        onSuccessWithMeta(rewrittenText, true, "AI");
                    }

                    @Override
                    public void onSuccessWithMeta(String rewrittenText, boolean usedRealLlm, String providerName) {
                        if (!isAdded() || binding == null || currentPost != requestedPost) return;
                        setReviewRewriteLoading(false, null);
                        if (currentStep != 3) return;

                        String finalUpdated = hasPartialSelection
                                ? PostReviewPolicy.applySectionReplacement(fullText, selStart, selEnd, rewrittenText)
                                : rewrittenText;

                        if (currentPost != null) {
                            currentPost.setUserApproved(false);
                            if (activePlatform == SocialPlatform.THREADS) {
                                currentPost.setContentThreads(finalUpdated);
                            } else {
                                currentPost.setContentFacebook(finalUpdated);
                            }
                        }
                        if (getActiveReviewPlatform() == activePlatform) {
                            previousReviewTextBeforeRewrite = fullText;
                            binding.btnUndoRewrite.setVisibility(View.VISIBLE);
                            binding.etReviewContent.setText(finalUpdated);
                            binding.etReviewContent.setSelection(binding.etReviewContent.getText().length());
                            updateCharCounterAndSafety(finalUpdated);
                        }

                        String toastMsg = usedRealLlm
                                ? "✨ " + providerName + getString(com.tuankiet.myapplication.R.string.message_updated) + actionName + "\"!"
                                : getString(com.tuankiet.myapplication.R.string.message_updated_2) + actionName + getString(com.tuankiet.myapplication.R.string.message_demo_mode);
                        Toast.makeText(getContext(), toastMsg, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(String error) {
                        if (!isAdded() || binding == null || currentPost != requestedPost) return;
                        setReviewRewriteLoading(false, null);
                        Toast.makeText(getContext(), "⚠️ " + error, Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    private void attachPreviewActions(PreviewDialogFragment dialog) {
        dialog.setOnPreviewActionListener(new PreviewDialogFragment.OnPreviewActionListener() {
                @Override
                public void onPostUpdated(Post updatedPost) {
                    if (!isAdded() || binding == null || updatedPost == null) return;
                    currentPost.setContentFacebook(updatedPost.getContentFacebook());
                    currentPost.setContentThreads(updatedPost.getContentThreads());
                    currentPost.setImageUrl(updatedPost.getImageUrl());
                    currentPost.setImagePrompt(updatedPost.getImagePrompt());
                    currentPost.setImageOptions(updatedPost.getImageOptions());
                    currentPost.setImageVariantIndex(updatedPost.getImageVariantIndex());
                    currentPost.setUserApproved(updatedPost.isUserApproved());
                    updateReviewTabContent();
                    bindReviewImage(currentPost, null);
                }

                @Override
                public void onApprovedForPublish(Post approvedPost, SocialPlatform activePlatform) {
                    if (!isAdded() || binding == null || approvedPost == null) return;
                    currentPost.setContentFacebook(approvedPost.getContentFacebook());
                    currentPost.setContentThreads(approvedPost.getContentThreads());
                    currentPost.setImageUrl(approvedPost.getImageUrl());
                    currentPost.setImagePrompt(approvedPost.getImagePrompt());
                    currentPost.setImageOptions(approvedPost.getImageOptions());
                    currentPost.setImageVariantIndex(approvedPost.getImageVariantIndex());
                    currentPost.setUserApproved(true);
                    executeApprovedDemoOrOfflinePublish();
                }
            });
    }

    private void setReviewRewriteLoading(boolean loading, String statusMessage) {
        isRewriteBusy = loading;
        if (binding == null) return;
        binding.layoutRewriteLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        if (statusMessage != null) {
            binding.tvRewriteLoadingText.setText(statusMessage);
        }
        binding.btnRewriteShorter.setEnabled(!loading);
        binding.btnRewriteFormal.setEnabled(!loading);
        binding.btnRewriteHook.setEnabled(!loading);
        binding.btnRetryCurrentChannel.setEnabled(!loading);
        binding.btnPublishNow.setEnabled(!loading && !isImageRegenBusy);
    }

    private void triggerRegenerateImage() {
        if (binding == null || currentPost == null || isImageRegenBusy) return;

        String currentContent = binding.etReviewContent.getText() != null
                ? binding.etReviewContent.getText().toString()
                : "";
        SocialPlatform platform = getActiveReviewPlatform();
        int nextVariant = currentPost.getImageVariantIndex() + 1;

        binding.cardReviewImage.setVisibility(View.VISIBLE);
        binding.btnRestoreImage.setVisibility(View.GONE);
        final int requestVersion = ++imageRequestVersion;
        final Post requestedPost = currentPost;
        setReviewImageLoading(true);
        orchestrator.regeneratePostImage(
                currentPost.getTopic(),
                currentContent,
                platform,
                currentPost.getImagePrompt(),
                nextVariant,
                new java.util.ArrayList<>(currentPost.getImageOptions()),
                new AIAgentOrchestrator.ImageGenerationCallback() {
                    @Override
                    public void onSuccess(PostIllustrationGenerator.GeneratedIllustration illustration) {
                        if (!isAdded() || binding == null || requestVersion != imageRequestVersion || currentPost != requestedPost) return;
                        currentPost.setImageUrl(illustration.imageUri);
                        currentPost.setImagePrompt(illustration.imagePrompt);
                        currentPost.setImageOptions(illustration.imageOptions);
                        currentPost.setImageVariantIndex(illustration.variantIndex);
                        currentPost.setUserApproved(false);

                        setReviewImageLoading(false);
                        bindReviewImage(currentPost, illustration.sourceLabel);

                        String msg = getString(illustration.imageOptions.isEmpty()
                                ? com.tuankiet.myapplication.R.string.web_image_fallback
                                : com.tuankiet.myapplication.R.string.web_images_ready);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(String error) {
                        if (!isAdded() || binding == null || requestVersion != imageRequestVersion || currentPost != requestedPost) return;
                        setReviewImageLoading(false);
                        Toast.makeText(getContext(), "⚠️ " + error, Toast.LENGTH_LONG).show();
                    }
                }
        );
    }

    private void setReviewImageLoading(boolean loading) {
        isImageRegenBusy = loading;
        if (binding == null) return;
        binding.overlayReviewImageLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.btnRegenerateImage.setEnabled(!loading);
        binding.btnRegenerateImage.setText(loading ? getString(com.tuankiet.myapplication.R.string.message_generating) : getString(com.tuankiet.myapplication.R.string.ui_generate_image_again));
        binding.btnPublishNow.setEnabled(!loading && !isRewriteBusy);
        binding.btnRemoveImage.setEnabled(!loading);
        binding.btnRestoreImage.setEnabled(!loading);
        binding.btnOpenPreviewDialog.setEnabled(!loading);
        binding.btnStartGenerate.setEnabled(!loading);
        com.tuankiet.myapplication.ui.preview.WebImageChoices.setEnabled(binding.webImageChoices, !loading);
    }

    private void bindReviewImage(Post post, String customSourceLabel) {
        if (binding == null || post == null || !isAdded()) return;
        com.tuankiet.myapplication.ui.preview.WebImageChoices.bind(binding.webImageChoices, post, false,
                () -> bindReviewImage(post, null));
        com.tuankiet.myapplication.ui.preview.WebImageChoices.setEnabled(binding.webImageChoices, !isImageRegenBusy);
        boolean hasImage = post.getImageUrl() != null && !post.getImageUrl().trim().isEmpty();
        if (!hasImage) {
            binding.cardReviewImage.setVisibility(View.GONE);
            binding.btnRestoreImage.setVisibility(View.VISIBLE);
            binding.tvImageSourceBadge.setText(getString(com.tuankiet.myapplication.R.string.message_no_image_attached_text_only));
            binding.tvImagePromptPreview.setText(getString(com.tuankiet.myapplication.R.string.message_image_removed_tap_add_ai_image_to_generate_again));
            return;
        }

        binding.cardReviewImage.setVisibility(View.VISIBLE);
        binding.btnRestoreImage.setVisibility(View.GONE);
        binding.tvImagePromptPreview.setText(
                post.getImagePrompt() != null && !post.getImagePrompt().trim().isEmpty()
                        ? getString(com.tuankiet.myapplication.R.string.message_image_prompt_2) + post.getImagePrompt().trim()
                        : getString(com.tuankiet.myapplication.R.string.message_image_prompt_minimal_3d_tech_illustration)
        );
        String sourceLabel = (customSourceLabel != null && !customSourceLabel.isEmpty())
                ? customSourceLabel
                : PostIllustrationGenerator.sourceLabel(requireContext(), post);
        binding.tvImageSourceBadge.setText(sourceLabel);

        PostIllustrationGenerator.loadIntoImageView(
                requireContext(),
                post.getImageUrl(),
                binding.ivReviewImagePreview,
                null
        );
    }

    private void requestHumanApprovalBeforePublish() {
        if (currentPost == null || binding == null) return;

        // Pre-validate with a temporary probe so user gets clear feedback before approval dialog
        boolean previousApproved = currentPost.isUserApproved();
        currentPost.setUserApproved(true);
        PostReviewPolicy.PublishGateResult gate = PostReviewPolicy.evaluatePublishGate(requireContext(), currentPost, true);
        currentPost.setUserApproved(previousApproved);

        if (!gate.allowed) {
            showPublishBlockedDialog(gate);
            return;
        }

        StringBuilder summary = new StringBuilder();
        summary.append(getString(com.tuankiet.myapplication.R.string.message_do_you_approve_the_content_and_illustration_for_publishing_n_n));
        if (currentPost.isTargetFacebook()) {
            PostReviewPolicy.CharCountResult fbCount = PostReviewPolicy.evaluateCharCount(
                    requireContext(), currentPost.getContentFacebook(), SocialPlatform.FACEBOOK);
            summary.append("• Facebook Page: ").append(fbCount.formattedCounter).append("\n");
        }
        if (currentPost.isTargetThreads()) {
            PostReviewPolicy.CharCountResult thCount = PostReviewPolicy.evaluateCharCount(
                    requireContext(), currentPost.getContentThreads(), SocialPlatform.THREADS);
            summary.append("• Threads: ").append(thCount.formattedCounter).append("\n");
        }
        if (currentPost.isTargetLinkedIn()) {
            PostReviewPolicy.CharCountResult liCount = PostReviewPolicy.evaluateCharCount(
                    requireContext(), currentPost.getContentLinkedIn(), SocialPlatform.LINKEDIN);
            summary.append("• LinkedIn: ").append(liCount.formattedCounter).append("\n");
        }
        summary.append(getString(com.tuankiet.myapplication.R.string.message_illustration_concept)).append(currentPost.getImageVariantIndex() + 1).append("\n");

        if (gate.hasSafetyWarning && gate.safetyWarningMessage != null) {
            summary.append(getString(com.tuankiet.myapplication.R.string.message_n_content_safety_warning_n)).append(gate.safetyWarningMessage);
        }

        com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(
                requireContext(),
                getString(com.tuankiet.myapplication.R.string.message_approve_and_publish),
                summary.toString().trim(),
                getString(com.tuankiet.myapplication.R.string.message_approve_and_publish_2),
                getString(com.tuankiet.myapplication.R.string.message_back_to_editing),
                false,
                () -> {
                    currentPost.setUserApproved(true);
                    executeApprovedDemoOrOfflinePublish();
                }
        );
    }

    private void showPublishBlockedDialog(PostReviewPolicy.PublishGateResult gate) {
        String neutralText = PostReviewPolicy.CODE_THREADS_LIMIT_EXCEEDED.equals(gate.code)
                ? getString(com.tuankiet.myapplication.R.string.message_shorten_with_ai_for_threads)
                : null;
        com.tuankiet.myapplication.util.AppDialogHelper.showActionSheet(
                requireContext(),
                getString(com.tuankiet.myapplication.R.string.message_please_edit_before_publishing),
                gate.blockReason != null ? gate.blockReason : "",
                getString(com.tuankiet.myapplication.R.string.message_close_and_edit),
                null,
                neutralText,
                null,
                null,
                () -> {
                    TabLayout.Tab threadsTab = binding != null ? binding.tabPlatformReview.getTabAt(1) : null;
                    if (threadsTab != null) {
                        threadsTab.select();
                    }
                    performRealAiRewrite(PostReviewPolicy.REWRITE_SHORTER);
                }
        );
    }

    public static int selectActivePublishWorkIndex(
            java.util.List<java.util.UUID> candidateIds,
            java.util.List<Boolean> candidateFinishedFlags,
            java.util.UUID scheduledWorkId,
            java.util.UUID[] trackedWorkIdHolder) {
        if (candidateIds == null || candidateFinishedFlags == null
                || candidateIds.isEmpty()
                || candidateIds.size() != candidateFinishedFlags.size()) {
            return -1;
        }
        java.util.UUID tracked = (trackedWorkIdHolder != null && trackedWorkIdHolder.length > 0)
                ? trackedWorkIdHolder[0] : null;
        if (tracked != null) {
            for (int i = 0; i < candidateIds.size(); i++) {
                java.util.UUID id = candidateIds.get(i);
                if (id != null && tracked.equals(id)) {
                    return i;
                }
            }
            return -1;
        }
        for (int i = 0; i < candidateIds.size(); i++) {
            java.util.UUID id = candidateIds.get(i);
            if (id != null && scheduledWorkId != null && scheduledWorkId.equals(id)) {
                if (trackedWorkIdHolder != null && trackedWorkIdHolder.length > 0) {
                    trackedWorkIdHolder[0] = id;
                }
                return i;
            }
        }
        for (int i = 0; i < candidateIds.size(); i++) {
            java.util.UUID id = candidateIds.get(i);
            Boolean finished = candidateFinishedFlags.get(i);
            if (id != null && Boolean.FALSE.equals(finished)) {
                if (trackedWorkIdHolder != null && trackedWorkIdHolder.length > 0) {
                    trackedWorkIdHolder[0] = id;
                }
                return i;
            }
        }
        return -1;
    }

    public static androidx.work.WorkInfo selectActivePublishWorkInfo(
            java.util.List<androidx.work.WorkInfo> workInfos,
            java.util.UUID scheduledWorkId,
            java.util.UUID[] trackedWorkIdHolder) {
        if (workInfos == null || workInfos.isEmpty()) return null;
        java.util.List<java.util.UUID> ids = new java.util.ArrayList<>(workInfos.size());
        java.util.List<Boolean> finishedFlags = new java.util.ArrayList<>(workInfos.size());
        for (androidx.work.WorkInfo info : workInfos) {
            ids.add(info != null ? info.getId() : null);
            finishedFlags.add(info == null || info.getState().isFinished());
        }
        int idx = selectActivePublishWorkIndex(ids, finishedFlags, scheduledWorkId, trackedWorkIdHolder);
        return idx >= 0 ? workInfos.get(idx) : null;
    }

    private void clearActivePublishWorkObserver() {
        if (activePublishWorkLiveData != null && activePublishWorkObserver != null) {
            activePublishWorkLiveData.removeObserver(activePublishWorkObserver);
        }
        activePublishWorkLiveData = null;
        activePublishWorkObserver = null;
    }

    private void executeApprovedDemoOrOfflinePublish() {
        if (currentPost == null) return;

        // Defense-in-depth: strictly re-verify Human-in-the-loop gate before mutating status
        PostReviewPolicy.PublishGateResult finalGate = PostReviewPolicy.evaluatePublishGate(requireContext(), currentPost, currentPost.isUserApproved());
        if (!finalGate.allowed) {
            showPublishBlockedDialog(finalGate);
            return;
        }

        // Đảm bảo có Idempotency Key duy nhất cho bài viết
        if (currentPost.getIdempotencyKey() == null || currentPost.getIdempotencyKey().trim().isEmpty()) {
            currentPost.setIdempotencyKey(java.util.UUID.randomUUID().toString());
        }

        com.tuankiet.myapplication.ui.home.HomeFragment.preparePostForManualRetry(currentPost);

        // Lưu vào SQLite
        if (currentPost.getId() == 0) {
            long newId = com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext()).insertPost(currentPost);
            currentPost.setId(newId);
        } else {
            com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext()).updatePost(currentPost);
        }

        boolean isOnline = com.tuankiet.myapplication.util.NetworkUtils.isNetworkAvailable(requireContext());
        if (isOnline) {
            // Xuất bản trực tiếp qua WorkManager với theo dõi trạng thái Realtime
            final long publishedPostId = currentPost.getId();
            if (activePublishProgressDialog != null && activePublishProgressDialog.isShowing()) {
                activePublishProgressDialog.dismiss();
            }
            com.google.android.material.bottomsheet.BottomSheetDialog progressDialog =
                    com.tuankiet.myapplication.util.AppDialogHelper.showLoadingSheet(
                            requireContext(),
                            getString(com.tuankiet.myapplication.R.string.message_publishing),
                            getString(com.tuankiet.myapplication.R.string.message_publishing_to_your_selected_channels_please_wait)
                    );
            progressDialog.setCancelable(true);
            progressDialog.setCanceledOnTouchOutside(true);
            progressDialog.setOnCancelListener(d -> {
                if (activePublishProgressDialog == progressDialog) {
                    activePublishProgressDialog = null;
                }
                clearActivePublishWorkObserver();
                if (isAdded()) {
                    Toast.makeText(getContext(), getString(R.string.create_publish_retrying_background), Toast.LENGTH_LONG).show();
                    resetFormAfterPublish();
                }
            });
            activePublishProgressDialog = progressDialog;

            final java.util.UUID scheduledWorkId = com.tuankiet.myapplication.worker.PostPublisherWorker.schedulePostPublish(
                    requireContext(),
                    publishedPostId,
                    currentPost.getIdempotencyKey()
            );

            clearActivePublishWorkObserver();

            final java.util.UUID[] trackedWorkId = {null};
            final boolean[] sawRunning = {false};
            final boolean[] retryToastShown = {false};
            final boolean[] handledFinished = {false};
            androidx.lifecycle.LiveData<java.util.List<androidx.work.WorkInfo>> workLiveData =
                    androidx.work.WorkManager.getInstance(requireContext())
                            .getWorkInfosForUniqueWorkLiveData("publish_post_" + publishedPostId);
            androidx.lifecycle.Observer<java.util.List<androidx.work.WorkInfo>> workObserver = workInfos -> {
                if (!isAdded() || workInfos == null || workInfos.isEmpty()) return;
                androidx.work.WorkInfo workInfo = selectActivePublishWorkInfo(workInfos, scheduledWorkId, trackedWorkId);
                if (workInfo == null) return;
                if (workInfo.getState() == androidx.work.WorkInfo.State.RUNNING) {
                    sawRunning[0] = true;
                    return;
                }
                if (sawRunning[0] && workInfo.getState() == androidx.work.WorkInfo.State.ENQUEUED) {
                    if (progressDialog.isShowing()) {
                        progressDialog.dismiss();
                    }
                    if (activePublishProgressDialog == progressDialog) {
                        activePublishProgressDialog = null;
                    }
                    if (!retryToastShown[0]) {
                        retryToastShown[0] = true;
                        Toast.makeText(getContext(), getString(R.string.create_publish_retrying_background), Toast.LENGTH_LONG).show();
                    }
                    return;
                }
                if (workInfo.getState().isFinished()) {
                    if (handledFinished[0]) return;
                    handledFinished[0] = true;
                    clearActivePublishWorkObserver();
                    if (progressDialog.isShowing()) {
                        progressDialog.dismiss();
                    }
                    if (activePublishProgressDialog == progressDialog) {
                        activePublishProgressDialog = null;
                    }
                    if (currentPost == null || currentPost.getId() != publishedPostId) return;

                    Post updatedPost = com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext()).getPostById(publishedPostId);
                    if (updatedPost == null) {
                        updatedPost = currentPost;
                    } else {
                        currentPost = updatedPost;
                    }

                    if (workInfo.getState() == androidx.work.WorkInfo.State.SUCCEEDED) {
                        com.tuankiet.myapplication.worker.CommentSyncWorker.scheduleSimulatedSync(requireContext(), 12);
                        if (!isHidden() && isResumed()) {
                            showPublishSuccessBottomSheet(updatedPost);
                        } else {
                            resetFormAfterPublish();
                        }
                    } else {
                        String errorMsg = workInfo.getOutputData().getString(com.tuankiet.myapplication.worker.PostPublisherWorker.OUTPUT_ERROR_MESSAGE);
                        if (errorMsg == null || errorMsg.isEmpty()) errorMsg = updatedPost.getPublishError();
                        if (errorMsg == null || errorMsg.isEmpty()) errorMsg = getString(com.tuankiet.myapplication.R.string.message_authentication_failed_or_the_server_rejected_the_post);

                        if (!isHidden() && isResumed()) {
                            com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                                    requireContext(),
                                    getString(com.tuankiet.myapplication.R.string.message_unable_to_publish),
                                    getString(com.tuankiet.myapplication.R.string.message_unable_to_finish_publishing_n_n) + errorMsg + getString(com.tuankiet.myapplication.R.string.message_n_ncheck_your_account_settings_or_try_again_later),
                                    getString(com.tuankiet.myapplication.R.string.message_ok),
                                    null,
                                    () -> {
                                        if (getActivity() instanceof MainActivity) {
                                            ((MainActivity) getActivity()).navigateToTab(R.id.nav_home);
                                        }
                                    },
                                    null
                            );
                        }
                    }
                }
            };
            activePublishWorkLiveData = workLiveData;
            activePublishWorkObserver = workObserver;
            workLiveData.observe(getViewLifecycleOwner(), workObserver);
        } else {
            // Chế độ Offline Queue (chỉ enqueue 1 work thống nhất để tránh chạy song song đăng trùng)
            com.tuankiet.myapplication.worker.PostPublisherWorker.schedulePostPublish(
                    requireContext(),
                    currentPost.getId(),
                    currentPost.getIdempotencyKey()
            );

            final boolean[] offlineResetDone = {false};
            com.google.android.material.bottomsheet.BottomSheetDialog offlineSheet =
                    com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                            requireContext(),
                            getString(com.tuankiet.myapplication.R.string.message_added_to_the_offline_queue),
                            getString(com.tuankiet.myapplication.R.string.message_your_device_is_offline_n_n)
                                    + getString(com.tuankiet.myapplication.R.string.message_your_post_is_queued_and_will_be_published_when_you_reconnect),
                            getString(com.tuankiet.myapplication.R.string.message_go_to_overview_2),
                            null,
                            () -> {
                                if (!offlineResetDone[0]) {
                                    offlineResetDone[0] = true;
                                    resetFormAfterPublish();
                                }
                                if (getActivity() instanceof MainActivity) {
                                    ((MainActivity) getActivity()).navigateToTab(R.id.nav_home);
                                }
                            },
                            null
                    );
            offlineSheet.setOnDismissListener(d -> {
                if (!offlineResetDone[0] && isAdded()) {
                    offlineResetDone[0] = true;
                    resetFormAfterPublish();
                }
            });
        }
    }

    private void resetFormAfterPublish() {
        imageRequestVersion++;
        if (orchestrator != null) {
            orchestrator.cancel();
        }
        currentPost = null;
        previousReviewTextBeforeRewrite = null;
        if (binding != null) {
            setReviewImageLoading(false);
            setReviewRewriteLoading(false, null);
            binding.etTopic.setText("");
            goToStep(1);
        } else {
            isImageRegenBusy = false;
            isRewriteBusy = false;
        }
    }

    public static boolean allTargetChannelsPublished(Post post) {
        if (post == null) return true;
        boolean fbDone = !post.isTargetFacebook() || post.isPublishedFacebook();
        boolean thDone = !post.isTargetThreads() || post.isPublishedThreads();
        return fbDone && thDone;
    }

    private void bindReviewData(Post post) {
        if (post == null || binding == null) return;
        previousReviewTextBeforeRewrite = null;
        binding.btnUndoRewrite.setVisibility(View.GONE);
        bindReviewImage(post, null);

        if (post.isTargetFacebook()) {
            currentReviewPlatform = 0;
        } else if (post.isTargetThreads()) {
            currentReviewPlatform = 1;
        } else {
            currentReviewPlatform = 0;
        }
        isViewingFacebookTab = (currentReviewPlatform == 0);

        for (int i = 0; i < binding.tabPlatformReview.getTabCount(); i++) {
            TabLayout.Tab tab = binding.tabPlatformReview.getTabAt(i);
            if (tab != null) {
                boolean show = shouldShowChannelTab(post, i);
                tab.view.setVisibility(show ? View.VISIBLE : View.GONE);
                tab.view.setEnabled(show);
            }
        }

        if (binding.tabPlatformReview.getTabAt(currentReviewPlatform) != null) {
            binding.tabPlatformReview.getTabAt(currentReviewPlatform).select();
        }
        updateReviewTabContent();
    }

    private String resolveConnectedAuthorLabel(SocialPlatform platform, String fallbackLabel) {
        if (getContext() == null) return fallbackLabel;
        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(requireContext());
        if (platform == SocialPlatform.FACEBOOK) {
            String realPage = prefs.getFacebookPageName();
            if (realPage != null && !realPage.trim().isEmpty()) {
                return realPage.trim() + " (Facebook Page)";
            }
        } else if (platform == SocialPlatform.THREADS) {
            String realUser = prefs.getThreadsUsername();
            if (realUser != null && !realUser.trim().isEmpty() && !"threads_user".equalsIgnoreCase(realUser.trim())) {
                String h = realUser.trim();
                return (h.startsWith("@") ? h : "@" + h) + " (Threads)";
            }
        }
        for (SocialAccount acc : MockDataRepository.getInstance(requireContext()).getAccounts()) {
            if (acc.getPlatform() == platform) {
                if (platform == SocialPlatform.THREADS && acc.getHandle() != null && !acc.getHandle().trim().isEmpty()) {
                    String h = acc.getHandle().trim();
                    if (h.contains(" ")) h = "@aitech.vn";
                    return (h.startsWith("@") ? h : "@" + h) + " (Threads)";
                }
                if (acc.getAccountName() != null && !acc.getAccountName().trim().isEmpty()) {
                    return acc.getAccountName().trim() + (platform == SocialPlatform.FACEBOOK ? " (Facebook Page)" : " (Threads)");
                }
            }
        }
        return fallbackLabel;
    }

    private void updateReviewTabContent() {
        if (currentPost == null || binding == null) return;

        String contentToShow;
        if (currentReviewPlatform == 0) {
            binding.ivReviewPlatformIcon.setImageResource(R.drawable.ic_facebook);
            binding.tvReviewAuthorName.setText(resolveConnectedAuthorLabel(SocialPlatform.FACEBOOK, "Facebook Page"));
            binding.tvReviewSubInfo.setText(getString(com.tuankiet.myapplication.R.string.ui_just_now_public));
            contentToShow = currentPost.getContentFacebook();
        } else {
            binding.ivReviewPlatformIcon.setImageResource(R.drawable.ic_threads);
            binding.tvReviewAuthorName.setText(resolveConnectedAuthorLabel(SocialPlatform.THREADS, "Threads Account"));
            binding.tvReviewSubInfo.setText(getString(com.tuankiet.myapplication.R.string.message_just_now_open_conversation));
            contentToShow = currentPost.getContentThreads();
        }

        isSyncingReviewEditor = true;
        binding.etReviewContent.setText(contentToShow);
        isSyncingReviewEditor = false;
        updateCharCounterAndSafety(contentToShow);
    }

    private void openThreadsPublishDialog(String content) {
        com.google.android.material.bottomsheet.BottomSheetDialog threadsDialog = new com.google.android.material.bottomsheet.BottomSheetDialog(requireContext());
        com.tuankiet.myapplication.databinding.DialogThreadsPublishBinding dialogBinding =
                com.tuankiet.myapplication.databinding.DialogThreadsPublishBinding.inflate(getLayoutInflater());
        threadsDialog.setContentView(dialogBinding.getRoot());

        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(requireContext());
        String savedToken = prefs.getThreadsToken();
        if (savedToken != null && !savedToken.isEmpty()) {
            dialogBinding.etThreadsAccessToken.setText(savedToken);
        }
        String savedUserId = prefs.getThreadsUserId();
        if (savedUserId != null && !savedUserId.isEmpty() && !"me".equals(savedUserId)) {
            dialogBinding.etThreadsUserId.setText(savedUserId);
        }

        dialogBinding.btnCancelThreadsDialog.setOnClickListener(d -> threadsDialog.dismiss());
        dialogBinding.btnSubmitThreadsPublish.setOnClickListener(d -> {
            String token = dialogBinding.etThreadsAccessToken.getText().toString().trim();
            String userId = dialogBinding.etThreadsUserId.getText().toString().trim();

            if (token.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_paste_your_threads_user_access_token), Toast.LENGTH_SHORT).show();
                return;
            }

            // Preserve existing authenticated profile metadata instead of overwriting with defaults
            String effectiveUserId = !userId.isEmpty() ? userId : prefs.getThreadsUserId();
            if (effectiveUserId == null || effectiveUserId.trim().isEmpty()) {
                effectiveUserId = "me";
            }
            String existingUsername = prefs.getThreadsUsername();
            if (existingUsername == null || existingUsername.trim().isEmpty()) {
                existingUsername = "threads_user";
            }
            prefs.saveThreadsAccount(effectiveUserId, existingUsername, token, prefs.getThreadsRefreshToken(), 60L * 86400L);

            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_publishing_to_threads), Toast.LENGTH_SHORT).show();
            final android.content.Context appContext =
                    requireContext().getApplicationContext();
            final Post targetPost = currentPost;
            com.tuankiet.myapplication.util.RealSocialPublisher.postToThreadsViaApi(userId, token, content, new com.tuankiet.myapplication.util.RealSocialPublisher.ApiPublishCallback() {
                @Override
                public void onSuccess(String realPostUrl, String postId) {

                    // Lưu kết quả vào SQLite trên luồng nền để không làm đơ giao diện
                    new Thread(() -> {

                        boolean savedSuccessfully = false;

                        try {
                            com.tuankiet.myapplication.data.DatabaseHelper db =
                                    com.tuankiet.myapplication.data.DatabaseHelper.getInstance(appContext);
                            long rowId = db.saveThreadsPublication(
                                    postId,
                                    realPostUrl,
                                    content
                            );
                            if (targetPost != null) {
                                targetPost.setPublishedThreads(true);
                                targetPost.setThreadsPostId(postId);
                                targetPost.setThreadsPostUrl(realPostUrl);
                                targetPost.setStatus(Post.STATUS_PUBLISHED);
                                targetPost.setUserApproved(true);
                                if (targetPost.getId() == 0) {
                                    long insertedId = db.insertPost(targetPost);
                                    targetPost.setId(insertedId);
                                } else {
                                    db.updatePost(targetPost);
                                }
                            }
                            savedSuccessfully = rowId != -1L;

                        } catch (Exception e) {
                            android.util.Log.e(
                                    "ThreadsPublishing",
                                    "Không thể lưu bài đăng Threads vào SQLite",
                                    e
                            );
                        }

                        final boolean finalSaved = savedSuccessfully;

                        // Quay về luồng chính để cập nhật giao diện Android
                        new android.os.Handler(
                                android.os.Looper.getMainLooper()
                        ).post(() -> {

                            if (!isAdded()) return;

                            threadsDialog.dismiss();

                            boolean hasLink = realPostUrl != null
                                    && !realPostUrl.trim().isEmpty();

                            String message = getString(com.tuankiet.myapplication.R.string.message_meta_confirmed_that_the_post_was_published_n_n)
                                    + getString(com.tuankiet.myapplication.R.string.message_threads_post_id) + postId;

                            if (hasLink) {
                                message += getString(com.tuankiet.myapplication.R.string.message_n_npost_link) + realPostUrl;
                            } else {
                                message += getString(com.tuankiet.myapplication.R.string.message_n_nthe_post_link_is_not_available_yet);
                            }

                            if (finalSaved) {
                                message += getString(com.tuankiet.myapplication.R.string.message_n_npublishing_result_saved_on_this_device);
                            } else {
                                message += getString(com.tuankiet.myapplication.R.string.message_n_nunable_to_save_the_result_on_this_device)
                                        + getString(com.tuankiet.myapplication.R.string.message_nmeta_has_already_confirmed_publication)
                                        + getString(com.tuankiet.myapplication.R.string.message_nplease_avoid_publishing_again_immediately_to_prevent_duplicates);
                            }

                            com.google.android.material.bottomsheet.BottomSheetDialog resultSheet =
                                    com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                                            requireContext(),
                                            getString(com.tuankiet.myapplication.R.string.message_threads_publishing_result),
                                            message,
                                            hasLink
                                                    ? getString(com.tuankiet.myapplication.R.string.message_open_post_2)
                                                    : getString(com.tuankiet.myapplication.R.string.ui_close),
                                            hasLink ? getString(com.tuankiet.myapplication.R.string.ui_close) : null,
                                            hasLink ? () -> {
                                                try {
                                                    Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(realPostUrl));
                                                    startActivity(intent);
                                                } catch (Exception ignored) {}
                                            } : null,
                                            null
                                    );
                            resultSheet.setOnDismissListener(d -> {
                                if (isAdded() && currentPost == targetPost && allTargetChannelsPublished(targetPost)) {
                                    resetFormAfterPublish();
                                }
                            });
                        });

                    }).start();
                }

                @Override
                public void onError(String errorMessage) {
                    if (!isAdded() || getContext() == null) return;
                    com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                            requireContext(),
                            getString(com.tuankiet.myapplication.R.string.message_threads_publishing_error),
                            errorMessage != null ? errorMessage : "",
                            getString(com.tuankiet.myapplication.R.string.ui_close),
                            null,
                            null,
                            null
                    );
                }
            });
        });

        threadsDialog.show();
    }

    private void openMetaGraphPublishDialog(String content) {
        com.google.android.material.bottomsheet.BottomSheetDialog metaDialog = new com.google.android.material.bottomsheet.BottomSheetDialog(requireContext());
        com.tuankiet.myapplication.databinding.DialogMetaGraphPublishBinding dialogBinding =
                com.tuankiet.myapplication.databinding.DialogMetaGraphPublishBinding.inflate(getLayoutInflater());
        metaDialog.setContentView(dialogBinding.getRoot());

        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(requireContext());
        if (!prefs.getFacebookPageId().isEmpty()) {
            dialogBinding.etMetaPageId.setText(prefs.getFacebookPageId());
        }
        if (!prefs.getFacebookPageToken().isEmpty()) {
            dialogBinding.etMetaAccessToken.setText(prefs.getFacebookPageToken());
        }

        dialogBinding.btnCancelMetaDialog.setOnClickListener(d -> metaDialog.dismiss());
        dialogBinding.btnSubmitMetaPublish.setOnClickListener(d -> {
            String pageId = dialogBinding.etMetaPageId.getText().toString().trim();
            String token = dialogBinding.etMetaAccessToken.getText().toString().trim();

            if (pageId.isEmpty() || token.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_the_page_id_and_page_token), Toast.LENGTH_SHORT).show();
                return;
            }

            prefs.saveFacebookPageCredentials(pageId, token);

            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_publishing_to_facebook), Toast.LENGTH_SHORT).show();
            final Post targetPost = currentPost;
            com.tuankiet.myapplication.util.RealSocialPublisher.postToFacebookPageViaApi(pageId, token, content, new com.tuankiet.myapplication.util.RealSocialPublisher.ApiPublishCallback() {
                @Override
                public void onSuccess(String realPostUrl, String postId) {
                    if (targetPost != null && getContext() != null) {
                        com.tuankiet.myapplication.data.DatabaseHelper db =
                                com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext().getApplicationContext());
                        targetPost.setPublishedFacebook(true);
                        targetPost.setFbPostId(postId);
                        targetPost.setFbPostUrl(realPostUrl);
                        targetPost.setStatus(Post.STATUS_PUBLISHED);
                        targetPost.setUserApproved(true);
                        if (targetPost.getId() == 0) {
                            targetPost.setId(db.insertPost(targetPost));
                        } else {
                            db.updatePost(targetPost);
                        }
                    }
                    if (!isAdded() || getContext() == null) return;
                    if (metaDialog.isShowing()) {
                        metaDialog.dismiss();
                    }
                    boolean hasUrl = realPostUrl != null && (realPostUrl.startsWith("http://") || realPostUrl.startsWith("https://"));
                    com.google.android.material.bottomsheet.BottomSheetDialog resultSheet =
                            com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                                    requireContext(),
                                    getString(com.tuankiet.myapplication.R.string.message_published_to_facebook),
                                    getString(com.tuankiet.myapplication.R.string.message_your_post_is_available_on_your_page_n_npost_link) + (hasUrl ? realPostUrl : postId),
                                    hasUrl ? getString(com.tuankiet.myapplication.R.string.message_open_post) : getString(com.tuankiet.myapplication.R.string.ui_close),
                                    hasUrl ? getString(com.tuankiet.myapplication.R.string.ui_close) : null,
                                    hasUrl ? () -> {
                                        try {
                                            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(realPostUrl)));
                                        } catch (Exception ignored) {}
                                    } : null,
                                    null
                            );
                    resultSheet.setOnDismissListener(d -> {
                        if (isAdded() && currentPost == targetPost && allTargetChannelsPublished(targetPost)) {
                            resetFormAfterPublish();
                        }
                    });
                }

                @Override
                public void onError(String errorMessage) {
                    if (!isAdded() || getContext() == null) return;
                    com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                            requireContext(),
                            getString(com.tuankiet.myapplication.R.string.message_facebook_publishing_error),
                            errorMessage != null ? errorMessage : "",
                            getString(com.tuankiet.myapplication.R.string.ui_close),
                            null,
                            null,
                            null
                    );
                }
            });
        });

        metaDialog.show();
    }

    private void showPublishSuccessBottomSheet(Post post) {
        if (!isAdded() || getContext() == null || post == null) return;

        com.google.android.material.bottomsheet.BottomSheetDialog dialog =
                new com.google.android.material.bottomsheet.BottomSheetDialog(requireContext());
        com.tuankiet.myapplication.databinding.DialogPublishSuccessBinding dialogBinding =
                com.tuankiet.myapplication.databinding.DialogPublishSuccessBinding.inflate(getLayoutInflater());
        dialog.setContentView(dialogBinding.getRoot());

        // Facebook
        if (post.isTargetFacebook()) {
            dialogBinding.cardSuccessFacebook.setVisibility(View.VISIBLE);
            String fbUrl = post.getFbPostUrl();
            boolean hasRealFbUrl = fbUrl != null && (fbUrl.trim().startsWith("http://") || fbUrl.trim().startsWith("https://"));
            if (hasRealFbUrl) {
                final String targetFbUrl = fbUrl.trim();
                dialogBinding.tvSuccessFacebookUrl.setText(targetFbUrl);
                dialogBinding.tvSuccessFacebookUrl.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetFbUrl)));
                    } catch (Exception ignored) {}
                });
            } else {
                dialogBinding.tvSuccessFacebookUrl.setText(getString(R.string.ui_published_demo_no_url));
                dialogBinding.tvSuccessFacebookUrl.setOnClickListener(null);
            }
        } else {
            dialogBinding.cardSuccessFacebook.setVisibility(View.GONE);
        }

        // Threads
        if (post.isTargetThreads()) {
            dialogBinding.cardSuccessThreads.setVisibility(View.VISIBLE);
            String threadsUrl = post.getThreadsPostUrl();
            boolean hasRealThreadsUrl = threadsUrl != null && (threadsUrl.trim().startsWith("http://") || threadsUrl.trim().startsWith("https://"));
            if (hasRealThreadsUrl) {
                final String targetThreadsUrl = threadsUrl.trim();
                dialogBinding.tvSuccessThreadsUrl.setText(targetThreadsUrl);
                dialogBinding.tvSuccessThreadsUrl.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(targetThreadsUrl)));
                    } catch (Exception ignored) {}
                });
            } else {
                dialogBinding.tvSuccessThreadsUrl.setText(getString(R.string.ui_published_demo_no_url));
                dialogBinding.tvSuccessThreadsUrl.setOnClickListener(null);
            }
        } else {
            dialogBinding.cardSuccessThreads.setVisibility(View.GONE);
        }

        final boolean[] resetDone = {false};
        dialogBinding.btnSuccessGoDashboard.setOnClickListener(v -> {
            if (!resetDone[0]) {
                resetDone[0] = true;
                resetFormAfterPublish();
            }
            dialog.dismiss();
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).navigateToTab(R.id.nav_home);
            }
        });

        dialogBinding.btnSuccessDismiss.setOnClickListener(v -> {
            if (!resetDone[0]) {
                resetDone[0] = true;
                resetFormAfterPublish();
            }
            dialog.dismiss();
        });

        dialog.setOnDismissListener(d -> {
            if (!resetDone[0] && isAdded()) {
                resetDone[0] = true;
                resetFormAfterPublish();
            }
        });

        dialog.show();
    }

    @Override
    public void onDestroyView() {
        imageRequestVersion++;
        clearActivePublishWorkObserver();
        if (activeHookPickerDialog != null && activeHookPickerDialog.isShowing()) {
            activeHookPickerDialog.dismiss();
        }
        activeHookPickerDialog = null;
        if (activePublishProgressDialog != null && activePublishProgressDialog.isShowing()) {
            activePublishProgressDialog.dismiss();
        }
        activePublishProgressDialog = null;
        if (orchestrator != null) {
            orchestrator.shutdown();
            orchestrator = null;
        }
        super.onDestroyView();
        binding = null;
    }
}
