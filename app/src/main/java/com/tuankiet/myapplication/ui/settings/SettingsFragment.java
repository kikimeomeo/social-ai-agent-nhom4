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

    void refreshUsage() {
        if(binding!=null&&prefManager!=null)updateTokenMetrics(prefManager.getConfig());
    }

    private String usageText(com.tuankiet.myapplication.data.DatabaseHelper.UsageSummary usage) {
        return getString(R.string.usage_summary,usage.tokens,usage.requests,usage.unknownTokens,
                usage.reportedCost.toPlainString(),usage.reportedRequests,
                usage.estimatedCost.toPlainString(),usage.estimatedRequests,usage.unknownCosts);
    }

    private void updateTokenMetrics(LLMConfig config) {
        com.tuankiet.myapplication.data.DatabaseHelper db=com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext());
        java.util.Calendar day=java.util.Calendar.getInstance();
        day.set(java.util.Calendar.HOUR_OF_DAY,0);day.set(java.util.Calendar.MINUTE,0);
        day.set(java.util.Calendar.SECOND,0);day.set(java.util.Calendar.MILLISECOND,0);
        java.util.Calendar month=(java.util.Calendar)day.clone();month.set(java.util.Calendar.DAY_OF_MONTH,1);
        long until=System.currentTimeMillis()+1;
        binding.tvTodayTokens.setText(usageText(db.getUsageSummary(day.getTimeInMillis(),until)));
        binding.tvMonthTokens.setText(usageText(db.getUsageSummary(month.getTimeInMillis(),until)));
        binding.tvTotalTokens.setText(usageText(db.getUsageSummary(0,until)));
        binding.tvTotalCost.setText(getString(R.string.usage_legacy,config.getTotalTokensUsed(),config.getTotalCostUsd()));
        StringBuilder recent=new StringBuilder();
        for(com.tuankiet.myapplication.model.LlmUsageEvent event:db.getRecentUsage(8)) {
            if(recent.length()>0)recent.append("\n\n");
            String time=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(new java.util.Date(event.timestamp));
            recent.append(getString(R.string.usage_request,time,event.provider,event.actualModel,
                event.totalTokens==null?getString(R.string.usage_unknown):event.totalTokens.toString(),
                event.inputTokens==null?"—":event.inputTokens.toString(),event.outputTokens==null?"—":event.outputTokens.toString(),
                event.reportedCost==null?getString(R.string.usage_unknown):"$"+event.reportedCost.toPlainString(),event.httpStatus==0?"—":String.valueOf(event.httpStatus)));
        }
        binding.tvRecentUsage.setText(recent.length()==0?getString(R.string.usage_empty):recent.toString());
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
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_LONG).show();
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
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_SHORT).show();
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
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_SHORT).show();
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
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded()) {
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_LONG).show();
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
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.usage_legacy_reset), Toast.LENGTH_SHORT).show();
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

