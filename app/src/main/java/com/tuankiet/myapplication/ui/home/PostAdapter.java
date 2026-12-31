package com.tuankiet.myapplication.ui.home;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.tuankiet.myapplication.databinding.ItemPostCardBinding;
import com.tuankiet.myapplication.model.Post;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class PostAdapter extends RecyclerView.Adapter<PostAdapter.PostViewHolder> {

    public interface OnPostClickListener {
        void onPostClick(Post post);
    }

    private final List<Post> posts = new ArrayList<>();
    private final Map<Long, List<com.tuankiet.myapplication.data.DatabaseHelper.ChannelMetricSnapshot>> metricsByPostId = new HashMap<>();
    private OnPostClickListener listener;

    public void setPosts(List<Post> newPosts) {
        setPosts(newPosts, null);
    }

    public void setPosts(List<Post> newPosts,
                         Map<Long, List<com.tuankiet.myapplication.data.DatabaseHelper.ChannelMetricSnapshot>> metricsMap) {
        posts.clear();
        if (newPosts != null) {
            posts.addAll(newPosts);
        }
        metricsByPostId.clear();
        if (metricsMap != null) {
            metricsByPostId.putAll(metricsMap);
        }
        notifyDataSetChanged();
    }

    public void setOnPostClickListener(OnPostClickListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public PostViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemPostCardBinding binding = ItemPostCardBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new PostViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull PostViewHolder holder, int position) {
        holder.bind(posts.get(position));
    }

    @Override
    public int getItemCount() {
        return posts.size();
    }

    class PostViewHolder extends RecyclerView.ViewHolder {
        private final ItemPostCardBinding binding;

        PostViewHolder(ItemPostCardBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(Post post) {
            binding.tvTopicTitle.setText(post.getTopic());
            binding.tvToneBadge.setText(post.getTone() != null ? post.getTone() : binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.tone_expert));

            String snippet = firstNonEmpty(
                    post.getContentFacebook(),
                    post.getContentThreads(),
                    post.getContentLinkedIn()
            );
            binding.tvContentSnippet.setText(snippet.replace("\n", " "));

            binding.ivFbIcon.setVisibility(post.isTargetFacebook() ? View.VISIBLE : View.GONE);
            binding.ivThreadsIcon.setVisibility((post.isTargetThreads() || post.isTargetLinkedIn()) ? View.VISIBLE : View.GONE);

            // Status Badge
            String status = post.getStatus();
            if (Post.STATUS_PUBLISHED.equals(status)) {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_published));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#10B981"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#ECFDF5"));
            } else if (Post.STATUS_PUBLISHING.equals(status)) {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_publishing_2));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#C15F3C"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#F7EBE5"));
            } else if (Post.STATUS_HANDED_OFF.equals(status)) {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_handed_off));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#7C3AED"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#F5F3FF"));
            } else if (Post.STATUS_PENDING.equals(status)) {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_queued_offline));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#2563EB"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#EFF6FF"));
            } else if (Post.STATUS_DRAFT.equals(status)) {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_draft));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#F59E0B"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#FFFBEB"));
            } else {
                binding.tvStatusBadge.setText(binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_failed));
                binding.tvStatusBadge.setTextColor(Color.parseColor("#EF4444"));
                binding.tvStatusBadge.setBackgroundColor(Color.parseColor("#FEF2F2"));
            }

            // Per-channel status (only show if channels are not uniformly published/draft) & Quick open URL buttons
            StringBuilder channelSummary = new StringBuilder();
            boolean hideRedundantStatus = Post.STATUS_PUBLISHED.equals(status) || Post.STATUS_DRAFT.equals(status);
            if (!hideRedundantStatus) {
                if (post.isTargetFacebook()) {
                    channelSummary.append("FB: ").append(formatChannelLabel(post.getFbChannelStatus()));
                }
                if (post.isTargetThreads()) {
                    if (channelSummary.length() > 0) channelSummary.append("  •  ");
                    channelSummary.append("Threads: ").append(formatChannelLabel(post.getThreadsChannelStatus()));
                }
            }

            boolean hasFbUrl = isValidHttpUrl(post.getFbPostUrl());
            boolean hasThreadsUrl = isValidHttpUrl(post.getThreadsPostUrl());

            if (channelSummary.length() > 0) {
                binding.tvChannelStatus.setVisibility(View.VISIBLE);
                binding.tvChannelStatus.setText(channelSummary.toString());
            } else {
                binding.tvChannelStatus.setVisibility(View.INVISIBLE);
                binding.tvChannelStatus.setText("");
            }

            if (channelSummary.length() > 0 || hasFbUrl || hasThreadsUrl) {
                binding.layoutPostFooter.setVisibility(View.VISIBLE);
            } else {
                binding.layoutPostFooter.setVisibility(View.GONE);
            }

            if (hasFbUrl) {
                binding.btnOpenFbUrl.setVisibility(View.VISIBLE);
                binding.btnOpenFbUrl.setOnClickListener(v -> openExternalUrl(v, post.getFbPostUrl()));
            } else {
                binding.btnOpenFbUrl.setVisibility(View.GONE);
                binding.btnOpenFbUrl.setOnClickListener(null);
            }

            if (hasThreadsUrl) {
                binding.btnOpenThreadsUrl.setVisibility(View.VISIBLE);
                binding.btnOpenThreadsUrl.setOnClickListener(v -> openExternalUrl(v, post.getThreadsPostUrl()));
            } else {
                binding.btnOpenThreadsUrl.setVisibility(View.GONE);
                binding.btnOpenThreadsUrl.setOnClickListener(null);
            }

            android.content.Context ctx = binding.getRoot().getContext();
            List<com.tuankiet.myapplication.data.DatabaseHelper.ChannelMetricSnapshot> channelMetrics =
                    metricsByPostId.get(post.getId());
            if (channelMetrics == null) {
                channelMetrics = Collections.emptyList();
            }
            if (!channelMetrics.isEmpty()) {
                String likesLabel = ctx.getString(com.tuankiet.myapplication.R.string.ui_metric_likes);
                String commentsLabel = ctx.getString(com.tuankiet.myapplication.R.string.ui_metric_comments);
                String sharesLabel = ctx.getString(com.tuankiet.myapplication.R.string.ui_metric_shares);
                StringBuilder metricText = new StringBuilder();
                for (int i = 0; i < channelMetrics.size(); i++) {
                    com.tuankiet.myapplication.data.DatabaseHelper.ChannelMetricSnapshot snap = channelMetrics.get(i);
                    StringBuilder part = new StringBuilder();
                    if (snap.likes > 0) {
                        part.append(String.format(Locale.US, "%,d %s", snap.likes, likesLabel));
                    }
                    if (snap.comments > 0) {
                        if (part.length() > 0) part.append(" · ");
                        part.append(String.format(Locale.US, "%,d %s", snap.comments, commentsLabel));
                    }
                    if (snap.hasShares && snap.shares > 0) {
                        if (part.length() > 0) part.append(" · ");
                        part.append(String.format(Locale.US, "%,d %s", snap.shares, sharesLabel));
                    }
                    if (snap.reach > 0) {
                        String viewSnippet = ctx.getString(com.tuankiet.myapplication.R.string.analytics_views, snap.reach).replaceFirst("^\\s*·\\s*", "");
                        if (part.length() > 0) part.append(" · ");
                        part.append(viewSnippet);
                    }
                    double er = snap.engagementRate();
                    if (er > 0.0) {
                        String erSnippet = ctx.getString(com.tuankiet.myapplication.R.string.analytics_post_er, er).replaceFirst("^\\s*·\\s*", "");
                        if (part.length() > 0) part.append(" · ");
                        part.append(erSnippet);
                    }
                    if (part.length() > 0) {
                        if (metricText.length() > 0) metricText.append("  •  ");
                        String chPrefix = snap.platform == com.tuankiet.myapplication.model.SocialPlatform.THREADS ? "Threads" : "FB";
                        metricText.append(chPrefix).append(": ").append(part);
                    }
                }
                if (metricText.length() > 0) {
                    binding.tvMetrics.setVisibility(View.VISIBLE);
                    binding.tvMetrics.setText(metricText.toString());
                } else {
                    binding.tvMetrics.setVisibility(View.GONE);
                }
            } else {
                binding.tvMetrics.setVisibility(View.GONE);
            }

            CharSequence timeStr = DateUtils.getRelativeTimeSpanString(
                    post.getCreatedAt(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            binding.tvDate.setText(timeStr);

            binding.getRoot().setOnClickListener(v -> {
                if (listener != null) {
                    listener.onPostClick(post);
                }
            });
        }

        private String firstNonEmpty(String... values) {
            for (String value : values) {
                if (value != null && !value.trim().isEmpty()) {
                    return value;
                }
            }
            return "";
        }

        private String formatChannelLabel(String channelStatus) {
            if (Post.STATUS_PUBLISHED.equals(channelStatus)) return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_published_2);
            if (Post.STATUS_PUBLISHING.equals(channelStatus)) return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_publishing_3);
            if (Post.STATUS_HANDED_OFF.equals(channelStatus)) return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_handed_off_2);
            if (Post.STATUS_PENDING.equals(channelStatus)) return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_waiting_for_connection);
            if (Post.STATUS_FAILED.equals(channelStatus)) return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_error_2);
            return binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_draft_2);
        }

        private boolean isValidHttpUrl(String url) {
            return url != null && (url.startsWith("http://") || url.startsWith("https://"));
        }

        private void openExternalUrl(View anchor, String url) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                anchor.getContext().startActivity(intent);
            } catch (Exception e) {
                Toast.makeText(anchor.getContext(), binding.getRoot().getContext().getString(com.tuankiet.myapplication.R.string.message_unable_to_open_the_post_link), Toast.LENGTH_SHORT).show();
            }
        }
    }
}

