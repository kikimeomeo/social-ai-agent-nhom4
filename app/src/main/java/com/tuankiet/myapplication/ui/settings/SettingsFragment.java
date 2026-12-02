package com.tuankiet.myapplication.ui.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.SpinnerAdapter;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.fragment.app.Fragment;

import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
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
    private boolean updatingAccountUi = false;
    private boolean suppressModelAutoSave = false;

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

        setupSpinners();
        loadSettings();
        setupListeners();
    }

    private void setupSpinners() {
        updateSpinnersForProvider(LLMConfig.PROVIDER_GEMINI);
    }

    private ArrayAdapter<String> buildModelAdapter(String[] models) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                requireContext(), android.R.layout.simple_spinner_item, models
        );
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private void updateSpinnersForProvider(String provider) {
        String[] models;
        if (LLMConfig.PROVIDER_OPENAI.equalsIgnoreCase(provider)) {
            models = new String[] {
                "gpt-4o-mini",
                "gpt-4o",
                "gpt-3.5-turbo"
            };
        } else if (LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(provider)) {
            models = new String[] {
                "openai/gpt-4o-mini",
                "anthropic/claude-3.5-sonnet",
                "deepseek/deepseek-chat",
                "google/gemini-2.0-flash-lite-001"
            };
        } else {
            models = new String[] {
                "gemini-3.1-flash-lite",
                "gemini-2.5-flash-lite",
                "gemini-2.0-flash",
                "gemini-1.5-flash"
            };
        }

        suppressModelAutoSave = true;
        binding.spnModelPost.setAdapter(buildModelAdapter(models));
        binding.spnModelComment.setAdapter(buildModelAdapter(models));
        binding.spnModelImage.setAdapter(buildModelAdapter(models));
        binding.spnModelImage.post(() -> suppressModelAutoSave = false);
    }

    private void setSpinnerSelection(Spinner spinner, String value) {
        if (value == null) return;
        SpinnerAdapter adapter = spinner.getAdapter();
        if (adapter == null) return;
        for (int i = 0; i < adapter.getCount(); i++) {
            if (value.equals(adapter.getItem(i))) {
                spinner.setSelection(i, false);
                break;
            }
        }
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

        // 2. LLM Config
        LLMConfig config = prefManager.getConfig();
        suppressModelAutoSave = true;
        binding.switchDemoMode.setChecked(config.isDemoMode());
        updateApiKeyInputState(config.isDemoMode());

        LocaleListCompat appLocales = AppCompatDelegate.getApplicationLocales();
        String primaryLocale = !appLocales.isEmpty() && appLocales.get(0) != null
                ? appLocales.get(0).toLanguageTag()
                : getResources().getConfiguration().getLocales().get(0).toLanguageTag();
        if (primaryLocale != null && primaryLocale.toLowerCase(Locale.ROOT).startsWith("en")) {
            binding.rbEn.setChecked(true);
        } else {
            binding.rbVi.setChecked(true);
        }

        if (LLMConfig.PROVIDER_OPENAI.equalsIgnoreCase(config.getProvider())) {
            binding.rbOpenAI.setChecked(true);
        } else if (LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(config.getProvider())) {
            binding.rbOpenRouter.setChecked(true);
        } else {
            binding.rbGemini.setChecked(true);
        }
        updateSpinnersForProvider(config.getProvider());
        setSpinnerSelection(binding.spnModelPost, config.getPostGenerationModel());
        setSpinnerSelection(binding.spnModelComment, config.getCommentClassificationModel());
        setSpinnerSelection(binding.spnModelImage, config.getImagePromptModel());
        binding.spnModelImage.post(() -> suppressModelAutoSave = false);

        if (config.getApiKey() != null && !config.getApiKey().isEmpty()) {
            binding.etApiKey.setText(config.getApiKey());
            binding.tvApiKeyStatus.setVisibility(View.VISIBLE);
            binding.tvApiKeyStatus.setText(getString(com.tuankiet.myapplication.R.string.message_key_status_encrypted_api_key_saved) + config.getProvider() + ")");
            binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.status_green));
        } else {
            binding.tvApiKeyStatus.setVisibility(View.VISIBLE);
            binding.tvApiKeyStatus.setText(getString(com.tuankiet.myapplication.R.string.message_key_status_api_key_not_configured));
            binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.text_secondary));
        }

        updateHelperLinkText();

        // 3. Token metrics
        updateTokenMetrics(config);
    }

    private void updateApiKeyInputState(boolean isDemo) {
        binding.etApiKey.setEnabled(!isDemo);
        binding.btnValidateApiKey.setEnabled(!isDemo);
        binding.tilApiKey.setAlpha(isDemo ? 0.5f : 1.0f);
        binding.btnValidateApiKey.setAlpha(isDemo ? 0.5f : 1.0f);
    }

    private void updateHelperLinkText() {
        if (binding.rbOpenAI.isChecked()) {
            binding.tvGetApiKeyLink.setText(getString(com.tuankiet.myapplication.R.string.message_get_an_openai_api_key_at_platform_openai_com));
        } else if (binding.rbOpenRouter.isChecked()) {
            binding.tvGetApiKeyLink.setText(getString(com.tuankiet.myapplication.R.string.message_get_an_openrouter_key_at_openrouter_ai));
        } else {
            binding.tvGetApiKeyLink.setText(getString(com.tuankiet.myapplication.R.string.message_get_a_free_gemini_key_from_google_ai_studio));
        }
    }

    private String getSelectedProvider() {
        if (binding.rbOpenAI.isChecked()) return LLMConfig.PROVIDER_OPENAI;
        if (binding.rbOpenRouter.isChecked()) return LLMConfig.PROVIDER_OPENROUTER;
        return LLMConfig.PROVIDER_GEMINI;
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

        // Provider Selection Listener
        binding.rgProvider.setOnCheckedChangeListener((group, checkedId) -> {
            updateHelperLinkText();
            updateSpinnersForProvider(getSelectedProvider());
            if (!suppressModelAutoSave) {
                binding.spnModelImage.post(this::persistSelectedModels);
            }
        });

        AdapterView.OnItemSelectedListener modelAutoSaveListener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressModelAutoSave || !isAdded() || binding == null || prefManager == null) return;
                persistSelectedModels();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        };
        binding.spnModelPost.setOnItemSelectedListener(modelAutoSaveListener);
        binding.spnModelComment.setOnItemSelectedListener(modelAutoSaveListener);
        binding.spnModelImage.setOnItemSelectedListener(modelAutoSaveListener);

        // Helper Link Click Listener (Open Browser to Get Key)
        binding.tvGetApiKeyLink.setOnClickListener(v -> {
            String url = "https://aistudio.google.com/app/apikey";
            if (binding.rbOpenAI.isChecked()) {
                url = "https://platform.openai.com/api-keys";
            } else if (binding.rbOpenRouter.isChecked()) {
                url = "https://openrouter.ai/keys";
            }
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(intent);
            } catch (Exception e) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_unable_to_open_the_browser), Toast.LENGTH_SHORT).show();
            }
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

        // Toggle Demo Mode
        binding.switchDemoMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefManager.setDemoMode(isChecked);
            updateApiKeyInputState(isChecked);
            refreshAccountDisplay();
            String status = isChecked ? getString(com.tuankiet.myapplication.R.string.message_demo_mode_enabled_no_api_token_usage) : getString(com.tuankiet.myapplication.R.string.message_demo_mode_disabled_uses_your_api_key);
            Toast.makeText(getContext(), status, Toast.LENGTH_SHORT).show();
        });

        // Independent "Kiểm Tra Key" Button
        binding.btnValidateApiKey.setOnClickListener(v -> {
            String provider = getSelectedProvider();
            String apiKey = binding.etApiKey.getText() != null ?
                    binding.etApiKey.getText().toString().trim() : "";

            if (apiKey.isEmpty()) {
                Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_please_enter_an_api_key_to_check), Toast.LENGTH_SHORT).show();
                return;
            }

            binding.tvApiKeyStatus.setVisibility(View.VISIBLE);
            binding.tvApiKeyStatus.setText(getString(com.tuankiet.myapplication.R.string.message_checking_the_connection_to) + provider + "...");
            binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.primary));

            new AIAgentOrchestrator(requireContext()).validateApiKey(provider, apiKey, new AIAgentOrchestrator.ValidationCallback() {
                @Override
                public void onSuccess(String message) {
                    if (isAdded()) {
                        binding.tvApiKeyStatus.setText(message);
                        binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.status_green));
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_api_key_is_valid), Toast.LENGTH_SHORT).show();
                    }
                }

                @Override
                public void onError(String error) {
                    if (isAdded()) {
                        binding.tvApiKeyStatus.setText(error);
                        binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.status_red));
                        Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_api_key_connection_error), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        });

        // Save LLM Config Button
        binding.btnSaveApiKey.setOnClickListener(v -> {
            String provider = getSelectedProvider();
            String apiKey = binding.etApiKey.getText() != null ?
                    binding.etApiKey.getText().toString().trim() : "";
            boolean isDemo = binding.switchDemoMode.isChecked();

            String modelPost = binding.spnModelPost.getSelectedItem() != null ? binding.spnModelPost.getSelectedItem().toString() : "gemini-3.1-flash-lite";
            String modelComment = binding.spnModelComment.getSelectedItem() != null ? binding.spnModelComment.getSelectedItem().toString() : "gemini-2.5-flash-lite";
            String modelImage = binding.spnModelImage.getSelectedItem() != null ? binding.spnModelImage.getSelectedItem().toString() : "gemini-2.0-flash";

            prefManager.saveConfig(provider, apiKey, isDemo, modelPost, modelComment, modelImage);
            binding.tvApiKeyStatus.setVisibility(View.VISIBLE);
            if (isDemo) {
                binding.tvApiKeyStatus.setText(getString(com.tuankiet.myapplication.R.string.message_key_status_demo_mode));
                binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.primary));
            } else {
                binding.tvApiKeyStatus.setText(getString(com.tuankiet.myapplication.R.string.message_key_status_encrypted_api_key_saved) + provider + ")");
                binding.tvApiKeyStatus.setTextColor(getResources().getColor(R.color.status_green));
            }
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_ai_configuration_saved), Toast.LENGTH_SHORT).show();
        });

        // Reset Tokens
        binding.btnResetTokens.setOnClickListener(v -> {
            prefManager.resetTokenStats();
            LLMConfig updated = prefManager.getConfig();
            updateTokenMetrics(updated);
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_token_statistics_reset_to_zero), Toast.LENGTH_SHORT).show();
        });
    }

    private void persistSelectedModels() {
        if (binding == null || prefManager == null) return;
        LLMConfig current = prefManager.getConfig();
        String provider = getSelectedProvider();
        String apiKey = binding.etApiKey.getText() != null
                ? binding.etApiKey.getText().toString().trim()
                : current.getApiKey();
        boolean isDemo = binding.switchDemoMode.isChecked();
        String modelPost = binding.spnModelPost.getSelectedItem() != null
                ? binding.spnModelPost.getSelectedItem().toString()
                : current.getPostGenerationModel();
        String modelComment = binding.spnModelComment.getSelectedItem() != null
                ? binding.spnModelComment.getSelectedItem().toString()
                : current.getCommentClassificationModel();
        String modelImage = binding.spnModelImage.getSelectedItem() != null
                ? binding.spnModelImage.getSelectedItem().toString()
                : current.getImagePromptModel();
        prefManager.saveConfig(provider, apiKey, isDemo, modelPost, modelComment, modelImage);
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
        super.onDestroyView();
        binding = null;
    }
}

