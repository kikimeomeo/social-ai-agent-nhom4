package com.tuankiet.myapplication.ui.settings;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.OAuthManager;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.DialogChannelDetailBinding;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.AppDialogHelper;

import java.util.List;

public class ChannelDetailDialogFragment extends BottomSheetDialogFragment {

    private static final String ARG_PLATFORM = "platform_arg";
    private DialogChannelDetailBinding binding;
    private SocialPlatform platform = SocialPlatform.FACEBOOK;
    private Runnable onDismissCallback;

    public static ChannelDetailDialogFragment newInstance(SocialPlatform platform) {
        ChannelDetailDialogFragment fragment = new ChannelDetailDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_PLATFORM, platform.name());
        fragment.setArguments(args);
        return fragment;
    }

    public void setOnDismissCallback(Runnable callback) {
        this.onDismissCallback = callback;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            String platStr = getArguments().getString(ARG_PLATFORM, SocialPlatform.FACEBOOK.name());
            try {
                platform = SocialPlatform.valueOf(platStr);
            } catch (Exception ignored) {
                platform = SocialPlatform.FACEBOOK;
            }
        }
    }

    @NonNull
    @Override
    public android.app.Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        BottomSheetDialog dialog = (BottomSheetDialog) super.onCreateDialog(savedInstanceState);
        dialog.setOnShowListener(d -> {
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
            }
        });
        return dialog;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = DialogChannelDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        loadAccountData();
        setupListeners();
    }

    private void loadAccountData() {
        if (binding == null || getContext() == null) return;

        DatabaseHelper db = DatabaseHelper.getInstance(requireContext());
        List<SocialAccount> accounts = db.getAllAccounts();
        SocialAccount target = null;
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == platform) {
                target = acc;
                break;
            }
        }

        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(requireContext());
        boolean hasDedicatedFbPageToken = platform == SocialPlatform.FACEBOOK && prefs.hasDedicatedFacebookPageToken();

        if (platform == SocialPlatform.FACEBOOK) {
            binding.ivDetailPlatformIcon.setImageResource(R.drawable.ic_facebook);
            String pageName = (target != null && target.getAccountName() != null && !target.getAccountName().trim().isEmpty())
                    ? target.getAccountName()
                    : (!prefs.getFacebookPageName().isEmpty() ? prefs.getFacebookPageName() : "Facebook Page");
            String pageHandle = hasDedicatedFbPageToken && !prefs.getFacebookPageId().isEmpty()
                    ? "@" + prefs.getFacebookPageId()
                    : (target != null ? target.getHandle() : getString(com.tuankiet.myapplication.R.string.message_no_page_id_connected));
            binding.tvDetailAccountName.setText(pageName);
            binding.tvDetailHandle.setText(pageHandle);
            binding.tvCapPublish.setText(getString(com.tuankiet.myapplication.R.string.message_publish_to_facebook_page));
            binding.tvCapComments.setText(getString(com.tuankiet.myapplication.R.string.message_read_page_comments_and_mentions));
            binding.tvCapReplies.setText(getString(com.tuankiet.myapplication.R.string.message_controlled_ai_replies));
            binding.tvCapAnalytics.setText(getString(com.tuankiet.myapplication.R.string.message_track_reach_likes_shares_and_growth));
        } else {
            binding.ivDetailPlatformIcon.setImageResource(R.drawable.ic_threads);
            binding.tvDetailAccountName.setText(target != null ? target.getAccountName() : "Meta Threads");
            binding.tvDetailHandle.setText(target != null ? target.getHandle() : getString(com.tuankiet.myapplication.R.string.message_no_username_connected));
            binding.tvCapPublish.setText(getString(com.tuankiet.myapplication.R.string.message_publish_to_threads));
            binding.tvCapComments.setText(getString(com.tuankiet.myapplication.R.string.message_read_replies_and_mentions));
            binding.tvCapReplies.setText(getString(com.tuankiet.myapplication.R.string.message_controlled_ai_replies_with_negative_content_blocked));
            binding.tvCapAnalytics.setText(getString(com.tuankiet.myapplication.R.string.message_get_original_post_links_and_engagement_metrics));
        }

        boolean dbConnected = target != null && target.isConnected();
        boolean isConnected = prefs.isChannelEffectivelyConnected(platform, dbConnected);
        binding.tvDetailStatusBadge.setText(isConnected ? getString(com.tuankiet.myapplication.R.string.ui_connected) : getString(com.tuankiet.myapplication.R.string.message_not_connected));
        binding.tvDetailStatusBadge.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), isConnected ? R.color.status_green : R.color.text_muted));
        binding.tvDetailStatusBadge.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                androidx.core.content.ContextCompat.getColor(requireContext(), isConnected ? R.color.status_green_bg : R.color.bg_soft_fill)
        ));

        String statusMsg;
        if (hasDedicatedFbPageToken && isConnected && (target == null || !target.isConnected() || target.getStatusMessage() == null)) {
            statusMsg = getString(com.tuankiet.myapplication.R.string.message_account_connected);
        } else if (target != null && target.getStatusMessage() != null) {
            statusMsg = target.getStatusMessage();
        } else {
            statusMsg = isConnected
                    ? getString(com.tuankiet.myapplication.R.string.message_account_connected)
                    : getString(com.tuankiet.myapplication.R.string.message_connection_not_configured);
        }
        binding.tvDetailStatusMessage.setText(statusMsg);
    }

    private void setupListeners() {
        binding.btnDetailRefreshToken.setOnClickListener(v -> {
            if (!isAdded() || binding == null) return;
            binding.btnDetailRefreshToken.setEnabled(false);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_refreshing_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).checkAndRefreshTokenIfNeeded(platform, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform p, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnDetailRefreshToken.setEnabled(true);
                        String msg = (message != null && !message.trim().isEmpty())
                                ? message
                                : getString(com.tuankiet.myapplication.R.string.social_connection_updated);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        loadAccountData();
                    }
                }

                @Override
                public void onUnverified(SocialPlatform p, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnDetailRefreshToken.setEnabled(true);
                        String msg = (message != null && !message.trim().isEmpty())
                                ? message
                                : getString(com.tuankiet.myapplication.R.string.social_connection_error);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        loadAccountData();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded() && binding != null) {
                        binding.btnDetailRefreshToken.setEnabled(true);
                        String msg = (errorMessage != null && !errorMessage.trim().isEmpty())
                                ? errorMessage
                                : getString(com.tuankiet.myapplication.R.string.social_connection_error);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        loadAccountData();
                    }
                }
            });
        });

        binding.btnDetailOAuth.setOnClickListener(v -> {
            dismiss();
            OAuthManager.getInstance(requireContext()).launchOAuth(requireActivity(), platform);
        });

        binding.btnDetailDisconnect.setOnClickListener(v -> {
            if (!isAdded() || getContext() == null) return;
            AppDialogHelper.showConfirmSheet(
                    requireContext(),
                    getString(R.string.f1_disconnect_confirm_title),
                    getString(R.string.f1_disconnect_confirm_message, platform.getDisplayName()),
                    getString(R.string.f1_disconnect_confirm_positive),
                    getString(R.string.message_cancel),
                    true,
                    () -> {
                        if (!isAdded() || getContext() == null) return;
                        OAuthManager.getInstance(requireContext()).disconnectChannel(platform);
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_disconnected_and_removed_the_token_for) + platform.getDisplayName(), Toast.LENGTH_SHORT).show();
                        loadAccountData();
                    }
            );
        });

        binding.btnDetailClose.setOnClickListener(v -> dismiss());
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        if (onDismissCallback != null) {
            onDismissCallback.run();
        }
    }
}
