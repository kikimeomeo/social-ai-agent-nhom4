package com.tuankiet.myapplication.ui.settings;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.fragment.app.Fragment;

import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.OAuthManager;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.FragmentSettingsBinding;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;

import java.util.List;
import java.util.Locale;

public class SettingsFragment extends Fragment {

    private FragmentSettingsBinding binding;
    private SecurePreferenceManager prefManager;
    private MockDataRepository repository;
    private ApiSettingsController apiSettings;
    private boolean updatingAccountUi = false;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentSettingsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        prefManager = SecurePreferenceManager.getInstance(requireContext());
        repository = MockDataRepository.getInstance(requireContext());

        apiSettings = new ApiSettingsController(this, binding, prefManager);
        loadSettings();
        setupListeners();
    }

    public void loadSettings() {
        // 1. Accounts
        refreshAccountDisplay();

        // 1.1 Facebook & Threads Tokens
        String fbToken = prefManager.getFacebookToken();
        if (fbToken != null && !fbToken.isEmpty()) {
            binding.etSettingsFbToken.setText(fbToken);
        } else {
            binding.etSettingsFbToken.setText("");
        }

        String threadsToken = prefManager.getThreadsToken();
        if (threadsToken != null && !threadsToken.isEmpty()) {
            binding.etSettingsThreadsToken.setText(threadsToken);
        } else {
            binding.etSettingsThreadsToken.setText("");
        }

        apiSettings.load();
        LLMConfig config = prefManager.getConfig();
        String primaryLocale = getResources().getConfiguration().getLocales().get(0).getLanguage();
        if ("en".equals(primaryLocale)) binding.rbEn.setChecked(true); else binding.rbVi.setChecked(true);

        // 3. Token metrics
        updateTokenMetrics(config);
    }

    private void updateTokenMetrics(LLMConfig config) {
        binding.tvTotalTokens.setText(String.format(Locale.US, "%,d tokens", config.getTotalTokensUsed()));
        binding.tvTotalCost.setText(String.format(Locale.US, "$%.4f USD", config.getTotalCostUsd()));
        binding.tvTodayTokens.setText(String.format(Locale.US, "%,d tokens ($%.4f)", prefManager.getTodayTokens(), prefManager.getTodayCost()));
        binding.tvMonthTokens.setText(String.format(Locale.US, "%,d tokens ($%.4f)", prefManager.getThisMonthTokens(), prefManager.getThisMonthCost()));
    }

    private void setupListeners() {
        // Language Listener
        binding.rgLanguage.setOnCheckedChangeListener((group, checkedId) -> {
            String langTag = (checkedId == R.id.rbEn) ? "en" : "vi";
            AppCompatDelegate.setApplicationLocales(
                LocaleListCompat.forLanguageTags(langTag)
            );
        });

        // Facebook Channel Actions
        binding.btnConnectFbOAuth.setOnClickListener(v -> {
            OAuthManager.getInstance(requireContext()).launchOAuth(requireActivity(), SocialPlatform.FACEBOOK);
        });

        binding.btnSaveFbToken.setOnClickListener(v -> {
            String token = binding.etSettingsFbToken.getText() != null ?
                    binding.etSettingsFbToken.getText().toString().trim() : "";
            if (token.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_a_facebook_page_or_user_token), Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_validating_facebook_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).connectFacebookWithToken("", token, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), errorMessage, Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnRefreshFbToken.setOnClickListener(v -> {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_checking_facebook_page_connection), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).checkAndRefreshTokenIfNeeded(SocialPlatform.FACEBOOK, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), errorMessage, Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnDisconnectFb.setOnClickListener(v -> {
            com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(
                    requireContext(),
                    getString(R.string.ui_confirm_disconnect_title),
                    getString(R.string.ui_confirm_disconnect_fb_message),
                    getString(R.string.ui_disconnect),
                    getString(R.string.ui_cancel),
                    true,
                    () -> {
                        OAuthManager.getInstance(requireContext()).disconnectChannel(SocialPlatform.FACEBOOK);
                        binding.etSettingsFbToken.setText("");
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_disconnected_and_removed_the_facebook_token), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
            );
        });

        // Threads Channel Actions
        binding.btnConnectThreadsOAuth.setOnClickListener(v -> {
            OAuthManager.getInstance(requireContext()).launchOAuth(requireActivity(), SocialPlatform.THREADS);
        });

        binding.btnSaveThreadsToken.setOnClickListener(v -> {
            String token = binding.etSettingsThreadsToken.getText() != null ?
                    binding.etSettingsThreadsToken.getText().toString().trim() : "";
            if (token.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_a_threads_token), Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_validating_threads_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).connectThreadsWithToken(token, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), errorMessage, Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnRefreshThreadsToken.setOnClickListener(v -> {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_refreshing_threads_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).checkAndRefreshTokenIfNeeded(SocialPlatform.THREADS, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), errorMessage, Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnDisconnectThreads.setOnClickListener(v -> {
            com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(
                    requireContext(),
                    getString(R.string.ui_confirm_disconnect_title),
                    getString(R.string.ui_confirm_disconnect_threads_message),
                    getString(R.string.ui_disconnect),
                    getString(R.string.ui_cancel),
                    true,
                    () -> {
                        OAuthManager.getInstance(requireContext()).disconnectChannel(SocialPlatform.THREADS);
                        binding.etSettingsThreadsToken.setText("");
                        Toast.makeText(requireContext(), getString(com.tuankiet.myapplication.R.string.message_disconnected_and_removed_the_threads_token), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
            );
        });

        // Reset Tokens
        binding.btnResetTokens.setOnClickListener(v -> {
            prefManager.resetTokenStats();
            LLMConfig updated = prefManager.getConfig();
            updateTokenMetrics(updated);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_token_statistics_reset_to_zero), Toast.LENGTH_SHORT).show();
        });
    }

    private void refreshAccountDisplay() {
        if (binding == null) return;

        boolean demoMode = prefManager.isDemoMode();
        boolean realFbConnected = (prefManager.getFacebookToken() != null && !prefManager.getFacebookToken().trim().isEmpty())
                || (prefManager.getFacebookPageToken() != null && !prefManager.getFacebookPageToken().trim().isEmpty());
        boolean realThConnected = prefManager.getThreadsToken() != null && !prefManager.getThreadsToken().trim().isEmpty();

        List<SocialAccount> accounts = repository.getAccounts();
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == SocialPlatform.FACEBOOK) {
                if (realFbConnected) {
                    String pageName = prefManager.getFacebookPageName();
                    if (pageName == null || pageName.trim().isEmpty()) {
                        pageName = acc.getAccountName();
                    }
                    binding.tvSettingsFbDesc.setText(getString(com.tuankiet.myapplication.R.string.message_connected) + pageName);
                    binding.tvSettingsFbDesc.setTextColor(getResources().getColor(R.color.status_green));
                    String fbToken = prefManager.getFacebookToken();
                    if (fbToken != null && !fbToken.isEmpty() && binding.etSettingsFbToken.getText().toString().isEmpty()) {
                        binding.etSettingsFbToken.setText(fbToken);
                    }
                } else if (demoMode) {
                    binding.tvSettingsFbDesc.setText(getString(R.string.ui_demo_channel_status));
                    binding.tvSettingsFbDesc.setTextColor(getResources().getColor(R.color.primary_dark));
                } else {
                    String rawStatus = acc.getStatusMessage() != null ? acc.getStatusMessage() : "";
                    boolean isExpired = rawStatus.contains("hết hạn")
                            || rawStatus.toLowerCase(Locale.ROOT).contains("expired");
                    String msg = isExpired
                            ? getString(com.tuankiet.myapplication.R.string.message_token_expired_reconnect_your_account)
                            : getString(com.tuankiet.myapplication.R.string.message_not_connected_2);
                    binding.tvSettingsFbDesc.setText(msg);
                    binding.tvSettingsFbDesc.setTextColor(getResources().getColor(
                            isExpired ? R.color.status_red : R.color.text_muted));
                }
            } else if (acc.getPlatform() == SocialPlatform.THREADS) {
                if (realThConnected) {
                    String handle = prefManager.getThreadsUsername();
                    if (handle == null || handle.trim().isEmpty()) {
                        handle = acc.getHandle() != null ? acc.getHandle() : acc.getAccountName();
                    }
                    if (handle != null && !handle.startsWith("@")) {
                        handle = "@" + handle;
                    }
                    binding.tvSettingsThreadsDesc.setText(getString(com.tuankiet.myapplication.R.string.message_connected) + handle);
                    binding.tvSettingsThreadsDesc.setTextColor(getResources().getColor(R.color.status_green));
                    String token = prefManager.getThreadsToken();
                    if (token != null && !token.isEmpty() && binding.etSettingsThreadsToken.getText().toString().isEmpty()) {
                        binding.etSettingsThreadsToken.setText(token);
                    }
                } else if (demoMode) {
                    binding.tvSettingsThreadsDesc.setText(getString(R.string.ui_demo_channel_status));
                    binding.tvSettingsThreadsDesc.setTextColor(getResources().getColor(R.color.primary_dark));
                } else {
                    binding.tvSettingsThreadsDesc.setText(getString(com.tuankiet.myapplication.R.string.message_not_configured));
                    binding.tvSettingsThreadsDesc.setTextColor(getResources().getColor(R.color.text_muted));
                }
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null && prefManager != null) {
            refreshAccountDisplay();
            updateTokenMetrics(prefManager.getConfig());
        }
    }

    @Override
    public void onDestroyView() {
        if (apiSettings != null) apiSettings.close();
        super.onDestroyView();
        binding = null;
    }
}

