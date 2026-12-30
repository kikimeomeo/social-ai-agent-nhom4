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
    private String lastFbToken, lastThreadsToken;
    private final java.util.concurrent.ExecutorService usageExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final android.os.Handler usageHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private int usageVersion;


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
        binding.etDailyTokenLimit.setText(String.valueOf(prefManager.getDailyTokenLimit()));
        binding.etMonthlyCostLimit.setText(prefManager.getMonthlyCostLimit().toPlainString());
        binding.btnSaveBudget.setOnClickListener(v -> {
            try {
                String tokens = binding.etDailyTokenLimit.getText().toString().trim();
                String cost = binding.etMonthlyCostLimit.getText().toString().trim().replace(',', '.');
                prefManager.saveBudgetLimits(tokens.isEmpty() ? 0L : Long.parseLong(tokens),
                        cost.isEmpty() ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(cost));
                refreshUsage();
                Toast.makeText(requireContext(), R.string.f78_budget_saved, Toast.LENGTH_SHORT).show();
            } catch (IllegalArgumentException invalid) {
                binding.tvBudgetStatus.setText(R.string.f78_invalid_budget);
            }
        });
    }

    public void loadSettings() {
        if (binding == null || !isAdded() || prefManager == null) return;
        // 1. Accounts
        refreshAccountDisplay();

        // 1.1 Facebook & Threads Tokens
        String fbToken = prefManager.getFacebookPageToken();
        if (lastFbToken == null || !lastFbToken.equals(fbToken)) binding.etSettingsFbToken.setText(fbToken);
        lastFbToken = fbToken;
        String threadsToken = prefManager.getThreadsToken();
        if (lastThreadsToken == null || !lastThreadsToken.equals(threadsToken)) binding.etSettingsThreadsToken.setText(threadsToken);
        lastThreadsToken = threadsToken;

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
        if (binding == null) return;
        final FragmentSettingsBinding requestedBinding = binding;
        final int version = ++usageVersion;
        usageExecutor.execute(() -> {
            try {
        com.tuankiet.myapplication.data.DatabaseHelper db=com.tuankiet.myapplication.data.DatabaseHelper.getInstance(requireContext());
        java.util.Calendar day=java.util.Calendar.getInstance();
        day.set(java.util.Calendar.HOUR_OF_DAY,0);day.set(java.util.Calendar.MINUTE,0);
        day.set(java.util.Calendar.SECOND,0);day.set(java.util.Calendar.MILLISECOND,0);
        java.util.Calendar month=(java.util.Calendar)day.clone();month.set(java.util.Calendar.DAY_OF_MONTH,1);
        long until=System.currentTimeMillis()+1;
        String today = usageText(db.getUsageSummary(day.getTimeInMillis(),until));
        String monthText = usageText(db.getUsageSummary(month.getTimeInMillis(),until));
        String total = usageText(db.getUsageSummary(0,until));
        String legacy = getString(R.string.usage_legacy,config.getTotalTokensUsed(),config.getTotalCostUsd());
        StringBuilder recent=new StringBuilder();
        for(com.tuankiet.myapplication.model.LlmUsageEvent event:db.getRecentUsage(8)) {
            if(recent.length()>0)recent.append("\n\n");
            String time=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(new java.util.Date(event.timestamp));
            recent.append(getString(R.string.usage_request,time,event.provider,event.actualModel,
                event.totalTokens==null?getString(R.string.usage_unknown):event.totalTokens.toString(),
                event.inputTokens==null?"—":event.inputTokens.toString(),event.outputTokens==null?"—":event.outputTokens.toString(),
                event.reportedCost!=null?"$"+event.reportedCost.toPlainString()+" ("+getString(R.string.f78_reported)+")":event.estimatedCost!=null?"$"+event.estimatedCost.toPlainString()+" ("+getString(R.string.f78_estimated)+")":getString(R.string.usage_unknown),event.httpStatus==0?"—":String.valueOf(event.httpStatus)));
        }
        com.tuankiet.myapplication.util.LlmBudgetManager.Status budget = com.tuankiet.myapplication.util.LlmBudgetManager.current(requireContext());
        String recentText = recent.length()==0?getString(R.string.usage_empty):recent.toString();
        usageHandler.post(() -> {
            if (binding != requestedBinding || version != usageVersion) return;
            binding.tvTodayTokens.setText(today);
            binding.tvMonthTokens.setText(monthText);
            binding.tvTotalTokens.setText(total);
            binding.tvTotalCost.setText(legacy);
            binding.tvRecentUsage.setText(recentText);
            binding.tvBudgetStatus.setText(budget.level == com.tuankiet.myapplication.util.LlmBudgetManager.Level.BLOCKED ?
                    R.string.f78_budget_blocked : budget.level == com.tuankiet.myapplication.util.LlmBudgetManager.Level.WARNING ?
                    R.string.f78_budget_warning : R.string.f78_budget_available);
            binding.tvBudgetStatus.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(),
                    budget.level == com.tuankiet.myapplication.util.LlmBudgetManager.Level.BLOCKED ? R.color.status_red :
                    budget.level == com.tuankiet.myapplication.util.LlmBudgetManager.Level.WARNING ? R.color.status_amber : R.color.text_secondary));
        });
            } catch (RuntimeException error) {
                usageHandler.post(() -> {
                    if (binding == requestedBinding && version == usageVersion) binding.tvRecentUsage.setText(R.string.usage_unknown);
                });
            }
        });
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
            binding.btnSaveFbToken.setEnabled(false);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_validating_facebook_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).connectFacebookWithToken("", token, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnSaveFbToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded() && binding != null) {
                        binding.btnSaveFbToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnRefreshFbToken.setOnClickListener(v -> {
            binding.btnRefreshFbToken.setEnabled(false);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_checking_facebook_page_connection), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).checkAndRefreshTokenIfNeeded(SocialPlatform.FACEBOOK, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshFbToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onUnverified(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshFbToken.setEnabled(true);
                        rememberStoredTokens();
                        String msg = (message != null && !message.trim().isEmpty())
                                ? message
                                : getString(com.tuankiet.myapplication.R.string.social_connection_error);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshFbToken.setEnabled(true);
                        rememberStoredTokens();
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
                        if (!isAdded() || binding == null) return;
                        OAuthManager.getInstance(requireContext()).disconnectChannel(SocialPlatform.FACEBOOK);
                        binding.etSettingsFbToken.setText("");
                        rememberStoredTokens();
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
            binding.btnSaveThreadsToken.setEnabled(false);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_validating_threads_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).connectThreadsWithToken(token, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnSaveThreadsToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded() && binding != null) {
                        binding.btnSaveThreadsToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_error), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
                }
            });
        });

        binding.btnRefreshThreadsToken.setOnClickListener(v -> {
            binding.btnRefreshThreadsToken.setEnabled(false);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_refreshing_threads_token), Toast.LENGTH_SHORT).show();
            OAuthManager.getInstance(requireContext()).checkAndRefreshTokenIfNeeded(SocialPlatform.THREADS, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshThreadsToken.setEnabled(true);
                        rememberStoredTokens();
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.social_connection_updated), Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onUnverified(SocialPlatform platform, String message) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshThreadsToken.setEnabled(true);
                        rememberStoredTokens();
                        String msg = (message != null && !message.trim().isEmpty())
                                ? message
                                : getString(com.tuankiet.myapplication.R.string.social_connection_error);
                        Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
                        refreshAccountDisplay();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isAdded() && binding != null) {
                        binding.btnRefreshThreadsToken.setEnabled(true);
                        rememberStoredTokens();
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
                        if (!isAdded() || binding == null) return;
                        OAuthManager.getInstance(requireContext()).disconnectChannel(SocialPlatform.THREADS);
                        binding.etSettingsThreadsToken.setText("");
                        rememberStoredTokens();
                        Toast.makeText(requireContext(), getString(com.tuankiet.myapplication.R.string.message_disconnected_and_removed_the_threads_token), Toast.LENGTH_SHORT).show();
                        refreshAccountDisplay();
                    }
            );
        });

        // Reset Tokens
        binding.btnResetTokens.setOnClickListener(v -> {
            com.tuankiet.myapplication.util.AppDialogHelper.showConfirmSheet(requireContext(),
                    getString(R.string.usage_reset_legacy), getString(R.string.f78_reset_confirm),
                    getString(android.R.string.ok), getString(android.R.string.cancel), true, () -> {
            if (!isAdded() || binding == null) return;
            prefManager.resetTokenStats();
            LLMConfig updated = prefManager.getConfig();
            updateTokenMetrics(updated);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.usage_legacy_reset), Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void rememberStoredTokens() {
        String facebook = prefManager.getFacebookPageToken();
        String threads = prefManager.getThreadsToken();
        if (binding != null) {
            if (binding.etSettingsFbToken.getText().toString().equals(lastFbToken)) binding.etSettingsFbToken.setText(facebook);
            if (binding.etSettingsThreadsToken.getText().toString().equals(lastThreadsToken)) binding.etSettingsThreadsToken.setText(threads);
        }
        lastFbToken = facebook;
        lastThreadsToken = threads;
    }

    void refreshAccountDisplay() {
        if (binding == null || prefManager == null) return;
        List<SocialAccount> accounts = repository.getAccounts();
        renderAccount(binding.tvSettingsFbDesc, SocialPlatform.FACEBOOK, accounts);
        renderAccount(binding.tvSettingsThreadsDesc, SocialPlatform.THREADS, accounts);
    }

    private void renderAccount(android.widget.TextView view, SocialPlatform platform, List<SocialAccount> accounts) {
        if (prefManager.getConfig().isDemoMode()) {
            view.setText(R.string.ui_demo_channel_status);
            view.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.primary_dark));
            return;
        }
        boolean facebook = platform == SocialPlatform.FACEBOOK;
        String token = facebook ? prefManager.getFacebookPageToken() : prefManager.getThreadsToken();
        boolean present = token != null && !token.trim().isEmpty();
        boolean expired = present && prefManager.isTokenExpired(platform);
        boolean connected = false;
        boolean storedAccount = false;
        for (SocialAccount account : accounts) {
            if (account.getPlatform() == platform && !("unconnected-" + platform.name()).equals(account.getId())) {
                connected = account.isConnected();
                storedAccount = true;
            }
        }
        boolean independentPage = facebook && prefManager.hasDedicatedFacebookPageToken();
        if (expired || (present && !independentPage && storedAccount && !connected)) {
            view.setText(R.string.message_token_expired_reconnect_your_account);
            view.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.status_red));
        } else if (present) {
            String name = facebook ? prefManager.getFacebookPageName() : prefManager.getThreadsUsername();
            view.setText((connected ? getString(R.string.message_connected) : getString(R.string.f78_token_saved)) +
                    (name == null ? "" : name));
            view.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), connected ? R.color.status_green : R.color.text_secondary));
        } else {
            view.setText(R.string.message_not_connected_2);
            view.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.text_muted));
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
        usageVersion++;
        lastFbToken = null;
        lastThreadsToken = null;
        usageHandler.removeCallbacksAndMessages(null);
        if (apiSettings != null) apiSettings.close();
        super.onDestroyView();
        binding = null;
    }
    @Override public void onDestroy() {
        usageExecutor.shutdownNow();
        super.onDestroy();
    }

}

