package com.tuankiet.myapplication.ui.home;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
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

import java.util.List;
import java.util.UUID;

public class HomeFragment extends Fragment {

    private FragmentHomeBinding binding;
    private PostAdapter adapter;
    private MockDataRepository repository;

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
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_latest_data_loaded), Toast.LENGTH_SHORT).show();
        });
    }

    private void openChannelDetail(SocialPlatform platform) {
        com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment dialog =
                com.tuankiet.myapplication.ui.settings.ChannelDetailDialogFragment.newInstance(platform);
        dialog.setOnDismissCallback(this::loadData);
        dialog.show(getParentFragmentManager(), "ChannelDetailDialog_" + platform.name());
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
            dialog.setOnPreviewActionListener(new PreviewDialogFragment.OnPreviewActionListener() {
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
            });
            dialog.show(getParentFragmentManager(), "HomePreviewDialog");
        });
    }

    private void publishApprovedPostFromHome(Post post, SocialPlatform activePlatform) {
        if (post.getIdempotencyKey() == null || post.getIdempotencyKey().trim().isEmpty()) {
            post.setIdempotencyKey(UUID.randomUUID().toString());
        }
        post.setUserApproved(true);
        post.setStatus(Post.STATUS_PENDING);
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
                        new AlertDialog.Builder(requireContext())
                                .setTitle(getString(com.tuankiet.myapplication.R.string.message_publishing_error))
                                .setMessage(errorMsg)
                                .setPositiveButton(getString(com.tuankiet.myapplication.R.string.ui_close), null)
                                .show();
                    }
                });
    }

    public void loadData() {
        if (binding == null) return;

        boolean demoMode = SecurePreferenceManager
                .getInstance(requireContext())
                .isDemoMode();

        binding.tvHomeModeBadge.setVisibility(
                demoMode ? View.VISIBLE : View.GONE
        );

        // Accounts info
        List<SocialAccount> accounts = repository.getAccounts();
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == SocialPlatform.FACEBOOK) {
                String fbName = acc.getAccountName() != null ? acc.getAccountName().replace("Vietnam", "VN") : "AI Tech VN";
                binding.tvFbPageName.setText(fbName);
                binding.tvFbFollowers.setText(acc.getFollowerCount() + getString(com.tuankiet.myapplication.R.string.message_followers));
                binding.tvFbStatus.setText(acc.isConnected() ? getString(com.tuankiet.myapplication.R.string.ui_connected) : getString(com.tuankiet.myapplication.R.string.message_not_connected));
                binding.tvFbStatus.setTextColor(getResources().getColor(acc.isConnected() ? R.color.status_green : R.color.text_muted));
            } else if (acc.getPlatform() == SocialPlatform.THREADS) {
                String thName = acc.getHandle() != null ? acc.getHandle() : "@aitech.vn";
                binding.tvThreadsProfileName.setText(thName);
                binding.tvThreadsFollowers.setText(acc.getFollowerCount() + getString(com.tuankiet.myapplication.R.string.message_followers));
                binding.tvThreadsStatus.setText(acc.isConnected() ? getString(com.tuankiet.myapplication.R.string.ui_connected) : getString(com.tuankiet.myapplication.R.string.message_not_connected));
                binding.tvThreadsStatus.setTextColor(getResources().getColor(acc.isConnected() ? R.color.status_green : R.color.text_muted));
            }
        }

        // KPIs
        AnalyticsData analytics = repository.getAnalyticsData();
        binding.tvTotalPostsCount.setText(String.valueOf(analytics.getTotalPostsCreated()));
        binding.tvWeeklyEngagement.setText(String.format("%,d", analytics.getWeeklyEngagement()));
        binding.tvPendingComments.setText(String.valueOf(analytics.getPendingComments()));

        // Posts
        List<Post> posts = repository.getPosts();
        adapter.setPosts(posts);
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
}

