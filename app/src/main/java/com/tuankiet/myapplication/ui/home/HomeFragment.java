package com.tuankiet.myapplication.ui.home;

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
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.databinding.FragmentHomeBinding;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.ui.preview.PreviewDialogFragment;
import com.tuankiet.myapplication.util.NetworkUtils;
import com.tuankiet.myapplication.worker.CommentSyncWorker;
import com.tuankiet.myapplication.worker.PostPublisherWorker;

import androidx.appcompat.app.AlertDialog;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HomeFragment extends Fragment {

    public enum ChannelDisplayState {
        CONNECTED,
        EXPIRED,
        DEMO,
        DISCONNECTED
    }

    public static ChannelDisplayState resolveFacebookDisplayState(
            String primaryOAuthToken,
            String effectivePageToken,
            boolean dbConnected,
            boolean primaryOAuthExpired,
            boolean demoMode) {
        return resolveFacebookDisplayState(
                primaryOAuthToken, effectivePageToken, dbConnected, primaryOAuthExpired, false, demoMode
        );
    }

    public static ChannelDisplayState resolveFacebookDisplayState(
            String primaryOAuthToken,
            String effectivePageToken,
            boolean dbConnected,
            boolean primaryOAuthExpired,
            boolean dedicatedPageExpired,
            boolean demoMode) {
        String primary = primaryOAuthToken != null ? primaryOAuthToken.trim() : "";
        String page = effectivePageToken != null ? effectivePageToken.trim() : "";
        boolean hasDedicatedPageToken = !page.isEmpty() && !page.equals(primary);
        if (hasDedicatedPageToken) {
            return dedicatedPageExpired ? ChannelDisplayState.EXPIRED : ChannelDisplayState.CONNECTED;
        }
        if (!primary.isEmpty()) {
            return (!dbConnected || primaryOAuthExpired)
                    ? ChannelDisplayState.EXPIRED
                    : ChannelDisplayState.CONNECTED;
        }
        return demoMode ? ChannelDisplayState.DEMO : ChannelDisplayState.DISCONNECTED;
    }

    public static String resolveThreadsDisplayHandle(
            boolean realConnected,
            @Nullable String prefsUsername,
            @Nullable String accountHandle) {
        String candidate = null;
        if (realConnected && prefsUsername != null && !prefsUsername.trim().isEmpty()) {
            candidate = prefsUsername.trim();
        } else if (accountHandle != null && !accountHandle.trim().isEmpty()) {
            candidate = accountHandle.trim();
        }
        if (candidate == null || candidate.isEmpty() || candidate.contains(" ") || "@".equals(candidate)) {
            return "Threads";
        }
        return candidate.startsWith("@") ? candidate : ("@" + candidate);
    }

    public static void preparePostForManualRetry(Post post) {
        if (post == null) return;
        post.setUserApproved(true);
        post.setStatus(Post.STATUS_PENDING);
        post.setRetryCount(0);
        post.setPublishError(null);
        if (post.isTargetFacebook() && !post.isPublishedFacebook()) {
            post.setFbChannelStatus(Post.STATUS_PENDING);
            post.setFbError(null);
        }
        if (post.isTargetThreads() && !post.isPublishedThreads()) {
            post.setThreadsChannelStatus(Post.STATUS_PENDING);
            post.setThreadsError(null);
        }
    }

    private FragmentHomeBinding binding;
    private PostAdapter adapter;
    private MockDataRepository repository;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        repository = MockDataRepository.getInstance(requireContext());
        setupRecyclerView();
        loadData();

        binding.fabCreatePost.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).navigateToTab(R.id.nav_create);
            }
        });

        binding.qaCreate.setOnClickListener(v -> navigateTo(R.id.nav_create));
        binding.qaInbox.setOnClickListener(v -> navigateTo(R.id.nav_inbox));
        binding.qaAnalytics.setOnClickListener(v -> navigateTo(R.id.nav_analytics));
        binding.qaSettings.setOnClickListener(v -> navigateTo(R.id.nav_settings));
        binding.btnHomeBell.setOnClickListener(v -> navigateTo(R.id.nav_inbox));
        binding.bannerPendingComments.setOnClickListener(v -> navigateTo(R.id.nav_inbox));
        binding.tvManageChannels.setOnClickListener(v -> navigateTo(R.id.nav_settings));

        binding.cardFbChannel.setOnClickListener(v -> openChannelDetail(SocialPlatform.FACEBOOK));
        binding.cardThreadsChannel.setOnClickListener(v -> openChannelDetail(SocialPlatform.THREADS));

        binding.tvViewAll.setOnClickListener(v -> {
            loadData();
            if (getContext() == null) return;
            android.content.Context appContext = requireContext().getApplicationContext();
            if (!NetworkUtils.isNetworkAvailable(appContext)) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_latest_data_loaded), Toast.LENGTH_SHORT).show();
                return;
            }
            binding.tvViewAll.setEnabled(false);
            syncExecutor.execute(() -> {
                boolean synced = com.tuankiet.myapplication.util.RealSocialPublisher.syncAllPublishedAnalyticsSync(appContext, true);
                mainHandler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    binding.tvViewAll.setEnabled(true);
                    loadData();
                    Toast.makeText(
                            getContext(),
                            synced
                                    ? getString(com.tuankiet.myapplication.R.string.message_analytics_updated)
                                    : getString(com.tuankiet.myapplication.R.string.message_latest_data_loaded),
                            Toast.LENGTH_SHORT
                    ).show();
                });
            });
        });
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        androidx.fragment.app.FragmentManager fm = getParentFragmentManager();
        androidx.fragment.app.Fragment existingPreview = fm.findFragmentByTag("HomePreviewDialog");
        if (existingPreview instanceof PreviewDialogFragment) {
            ((PreviewDialogFragment) existingPreview).setOnPreviewActionListener(createPreviewActionListener());
        }
        for (SocialPlatform platform : new SocialPlatform[]{SocialPlatform.FACEBOOK, SocialPlatform.THREADS}) {
            androidx.fragment.app.Fragment existingDetail = fm.findFragmentByTag("ChannelDetailDialog_" + platform.name());
            if (existingDetail instanceof com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment) {
                ((com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment) existingDetail)
                        .setOnDismissCallback(this::loadData);
            }
        }
    }

    private void openChannelDetail(SocialPlatform platform) {
        com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment dialog =
                com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment.newInstance(platform);
        dialog.setOnDismissCallback(this::loadData);
        dialog.show(getParentFragmentManager(), "ChannelDetailDialog_" + platform.name());
    }

    private PreviewDialogFragment.OnPreviewActionListener createPreviewActionListener() {
        return new PreviewDialogFragment.OnPreviewActionListener() {
            @Override
            public void onPostUpdated(Post updatedPost) {
                if (!isAdded() || updatedPost == null) return;
                repository.updatePost(updatedPost);
                loadData();
            }

            @Override
            public void onApprovedForPublish(Post approvedPost, SocialPlatform activePlatform) {
                if (!isAdded() || approvedPost == null) return;
                publishApprovedPostFromHome(approvedPost, activePlatform);
            }

            @Override
            public void onPostDeleted(Post deletedPost) {
                if (!isAdded()) return;
                loadData();
            }
        };
    }

    private void navigateTo(int tabId) {
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).navigateToTab(tabId);
        }
    }

    private void setupRecyclerView() {
        adapter = new PostAdapter();
        binding.rvRecentPosts.setLayoutManager(new LinearLayoutManager(getContext()));
        binding.rvRecentPosts.setAdapter(adapter);

        adapter.setOnPostClickListener(post -> {
            SocialPlatform initialPlatform = (post.isTargetThreads() && !post.isTargetFacebook())
                    ? SocialPlatform.THREADS
                    : SocialPlatform.FACEBOOK;
            PreviewDialogFragment dialog = PreviewDialogFragment.newInstance(post, initialPlatform);
            dialog.setOnPreviewActionListener(createPreviewActionListener());
            dialog.show(getParentFragmentManager(), "HomePreviewDialog");
        });
    }

    private void publishApprovedPostFromHome(Post post, SocialPlatform activePlatform) {
        if (post.getIdempotencyKey() == null || post.getIdempotencyKey().trim().isEmpty()) {
            post.setIdempotencyKey(UUID.randomUUID().toString());
        }
        preparePostForManualRetry(post);
        repository.updatePost(post);
        loadData();

        UUID workId = PostPublisherWorker.schedulePostPublish(
                requireContext(),
                post.getId(),
                post.getIdempotencyKey()
        );

        if (!NetworkUtils.isNetworkAvailable(requireContext())) {
            Toast.makeText(getContext(),
                    getString(com.tuankiet.myapplication.R.string.message_offline_post_added_to_the_publishing_queue) + activePlatform.getShortName() + ").",
                    Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_publishing_post), Toast.LENGTH_SHORT).show();
        WorkManager.getInstance(requireContext())
                .getWorkInfoByIdLiveData(workId)
                .observe(getViewLifecycleOwner(), workInfo -> {
                    if (!isAdded() || workInfo == null || !workInfo.getState().isFinished()) return;

                    loadData();
                    if (workInfo.getState() == WorkInfo.State.SUCCEEDED) {
                        CommentSyncWorker.scheduleSimulatedSync(requireContext(), 12);
                        Toast.makeText(getContext(),
                                getString(com.tuankiet.myapplication.R.string.message_published_successfully) + activePlatform.getShortName() + ")!",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Post updated = DatabaseHelper.getInstance(requireContext()).getPostById(post.getId());
                        String errorMsg = workInfo.getOutputData().getString(PostPublisherWorker.OUTPUT_ERROR_MESSAGE);
                        if ((errorMsg == null || errorMsg.isEmpty()) && updated != null) {
                            errorMsg = updated.getPublishError();
                        }
                        if (errorMsg == null || errorMsg.isEmpty()) {
                            errorMsg = getString(com.tuankiet.myapplication.R.string.message_unable_to_publish_please_check_your_channel_settings);
                        }
                        com.tuankiet.myapplication.util.AppDialogHelper.showInfoSheet(
                                requireContext(),
                                getString(com.tuankiet.myapplication.R.string.message_publishing_error),
                                errorMsg,
                                getString(com.tuankiet.myapplication.R.string.ui_close),
                                null,
                                null,
                                null
                        );
                    }
                });
    }

    public void loadData() {
        if (binding == null || !isAdded()) return;
        android.content.Context ctx = requireContext();

        boolean demoMode = SecurePreferenceManager
                .getInstance(ctx)
                .isDemoMode();

        binding.tvHomeModeBadge.setVisibility(
                demoMode ? View.VISIBLE : View.GONE
        );

        // Accounts info
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(ctx);
        String primaryFbToken = prefs.getFacebookToken() != null ? prefs.getFacebookToken().trim() : "";
        String pageFbToken = prefs.getFacebookPageToken() != null ? prefs.getFacebookPageToken().trim() : "";
        boolean hasThToken = prefs.getThreadsToken() != null && !prefs.getThreadsToken().trim().isEmpty();
        List<SocialAccount> accounts = repository.getAccounts();
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == SocialPlatform.FACEBOOK) {
                boolean fbTokenExpired = prefs.isFacebookTokenExpired();
                ChannelDisplayState fbState = resolveFacebookDisplayState(
                        primaryFbToken,
                        pageFbToken,
                        acc.isConnected(),
                        fbTokenExpired,
                        fbTokenExpired,
                        demoMode
                );
                boolean realFbConnected = fbState == ChannelDisplayState.CONNECTED;
                boolean fbExpired = fbState == ChannelDisplayState.EXPIRED;
                String fbName = realFbConnected && prefs.getFacebookPageName() != null && !prefs.getFacebookPageName().trim().isEmpty()
                        ? prefs.getFacebookPageName().trim()
                        : (acc.getAccountName() != null ? acc.getAccountName().replace("Vietnam", "VN") : "AI Tech VN");
                binding.tvFbPageName.setText(fbName);
                boolean hasRealFollowers = realFbConnected && acc.getFollowerCount() > 0 && acc.getFollowerCount() != 12450;
                binding.tvFbFollowers.setText(hasRealFollowers
                        ? acc.getFollowerCount() + getString(com.tuankiet.myapplication.R.string.message_followers)
                        : "—");
                if (realFbConnected) {
                    binding.tvFbStatus.setText(getString(com.tuankiet.myapplication.R.string.ui_connected));
                    binding.tvFbStatus.setTextColor(getResources().getColor(R.color.status_green));
                } else if (fbExpired) {
                    binding.tvFbStatus.setText(getString(com.tuankiet.myapplication.R.string.home_channel_token_expired));
                    binding.tvFbStatus.setTextColor(Color.parseColor("#EF4444"));
                } else if (demoMode) {
                    binding.tvFbStatus.setText(getString(com.tuankiet.myapplication.R.string.ui_demo_badge));
                    binding.tvFbStatus.setTextColor(getResources().getColor(R.color.primary_dark));
                } else {
                    binding.tvFbStatus.setText(getString(com.tuankiet.myapplication.R.string.message_not_connected));
                    binding.tvFbStatus.setTextColor(getResources().getColor(R.color.text_muted));
                }
            } else if (acc.getPlatform() == SocialPlatform.THREADS) {
                boolean thExpired = hasThToken && (!acc.isConnected() || prefs.isThreadsTokenExpired());
                boolean realThConnected = hasThToken && !thExpired;
                String rawHandle = resolveThreadsDisplayHandle(
                        realThConnected,
                        prefs.getThreadsUsername(),
                        acc.getHandle()
                );
                binding.tvThreadsProfileName.setText(rawHandle);
                boolean hasRealFollowers = realThConnected && acc.getFollowerCount() > 0 && acc.getFollowerCount() != 8920;
                binding.tvThreadsFollowers.setText(hasRealFollowers
                        ? acc.getFollowerCount() + getString(com.tuankiet.myapplication.R.string.message_followers)
                        : "—");
                if (realThConnected) {
                    binding.tvThreadsStatus.setText(getString(com.tuankiet.myapplication.R.string.ui_connected));
                    binding.tvThreadsStatus.setTextColor(getResources().getColor(R.color.status_green));
                } else if (thExpired) {
                    binding.tvThreadsStatus.setText(getString(com.tuankiet.myapplication.R.string.home_channel_token_expired));
                    binding.tvThreadsStatus.setTextColor(Color.parseColor("#EF4444"));
                } else if (demoMode) {
                    binding.tvThreadsStatus.setText(getString(com.tuankiet.myapplication.R.string.ui_demo_badge));
                    binding.tvThreadsStatus.setTextColor(getResources().getColor(R.color.primary_dark));
                } else {
                    binding.tvThreadsStatus.setText(getString(com.tuankiet.myapplication.R.string.message_not_connected));
                    binding.tvThreadsStatus.setTextColor(getResources().getColor(R.color.text_muted));
                }
            }
        }

        // KPIs
        AnalyticsData analytics = repository.getAnalyticsData();
        binding.tvTotalPostsCount.setText(String.valueOf(analytics.getTotalPostsCreated()));
        binding.tvWeeklyEngagement.setText(analytics.getWeeklyEngagement()<0?"—":String.format(Locale.US, "%,d", analytics.getWeeklyEngagement()));
        binding.tvPendingComments.setText(String.valueOf(analytics.getPendingComments()));
        binding.tvHeroWeekBadge.setVisibility(analytics.getWeeklyEngagement() > 0 ? View.VISIBLE : View.GONE);

        List<AnalyticsData.DayMetric> history = DatabaseHelper.getInstance(ctx).getAnalyticsHistory();
        boolean hasHistory = history != null && !history.isEmpty();
        binding.heroSparklineView.setVisibility(hasHistory ? View.VISIBLE : View.GONE);
        if (hasHistory) {
            binding.heroSparklineView.setMetrics(history);
        }
        bindHeroDayLabels(history);

        // Posts & pre-fetched channel metrics on background thread (avoids N+1 SQLite in PostAdapter)
        final android.content.Context appContext = ctx.getApplicationContext();
        if (!syncExecutor.isShutdown()) {
            syncExecutor.execute(() -> {
                List<Post> posts = repository.getPosts();
                DatabaseHelper db = DatabaseHelper.getInstance(appContext);
                Map<Long, List<DatabaseHelper.ChannelMetricSnapshot>> metricsMap = new HashMap<>();
                for (Post p : posts) {
                    if (p != null) {
                        metricsMap.put(p.getId(), db.getPostChannelMetrics(p.getId()));
                    }
                }
                mainHandler.post(() -> {
                    if (!isAdded() || binding == null || adapter == null) return;
                    adapter.setPosts(posts, metricsMap);
                });
            });
        }
    }

    private void bindHeroDayLabels(List<AnalyticsData.DayMetric> history) {
        if (binding == null) return;
        TextView[] dayViews = {
                binding.tvSparkDay0, binding.tvSparkDay1, binding.tvSparkDay2,
                binding.tvSparkDay3, binding.tvSparkDay4, binding.tvSparkDay5, binding.tvSparkDay6
        };
        if (history == null || history.isEmpty()) {
            binding.layoutHeroDays.setVisibility(View.GONE);
            return;
        }
        binding.layoutHeroDays.setVisibility(View.VISIBLE);
        int count = Math.min(history.size(), dayViews.length);
        for (int i = 0; i < dayViews.length; i++) {
            if (i < count) {
                dayViews[i].setVisibility(View.VISIBLE);
                dayViews[i].setText(history.get(i).getDayLabel());
            } else {
                dayViews[i].setVisibility(View.GONE);
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!com.tuankiet.myapplication.util.NetworkUtils.isNetworkAvailable(requireContext())) {
            android.widget.Toast.makeText(requireContext(), getString(com.tuankiet.myapplication.R.string.message_offline_showing_saved_data), android.widget.Toast.LENGTH_SHORT).show();
        }
        loadData();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        syncExecutor.shutdownNow();
    }
}

