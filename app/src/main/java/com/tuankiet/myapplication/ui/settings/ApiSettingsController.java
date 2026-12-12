package com.tuankiet.myapplication.ui.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import androidx.fragment.app.Fragment;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.FragmentSettingsBinding;
import com.tuankiet.myapplication.model.ApiProvider;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.util.ApiConnectionService;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** Owns only AI settings; social account settings stay in SettingsFragment. */
final class ApiSettingsController {
    private final Fragment fragment;
    private final FragmentSettingsBinding ui;
    private final SecurePreferenceManager prefs;
    private final ApiConnectionService service;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LLMConfig verified;
    private LLMConfig displayedDraft;
    private String lastPrimaryModel;
    private boolean loading, busy, closed, initialized;

    ApiSettingsController(Fragment fragment, FragmentSettingsBinding ui, SecurePreferenceManager prefs) {
        this.fragment = fragment; this.ui = ui; this.prefs = prefs;
        service=new ApiConnectionService(fragment.requireContext());
    }

    void load() {
        if (initialized) {
            loading = true;
            ui.switchDemoMode.setChecked(prefs.getConfig().isDemoMode());
            loading = false;
            return;
        }
        initialized = true;
        loading = true;
        String selected = prefs.getSelectedProvider();
        if (LLMConfig.PROVIDER_GROQ.equals(selected)) ui.rbGroq.setChecked(true);
        else if (LLMConfig.PROVIDER_OPENROUTER.equals(selected)) ui.rbOpenRouter.setChecked(true);
        else ui.rbGemini.setChecked(true);
        ui.switchDemoMode.setChecked(prefs.getConfig().isDemoMode());
        loadProvider();
        if (!ApiProvider.supported(selected)) status(R.string.api_legacy_provider);
        loading = false;
        ui.rgProvider.setOnCheckedChangeListener((group, id) -> { if (!loading) loadProvider(); });
        ui.etApiKey.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { invalidate(); }
            public void afterTextChanged(Editable e) {}
        });
        AdapterView.OnItemSelectedListener modelListener = new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!loading && !busy && parent == ui.spnModelPost
                        && !String.valueOf(ui.spnModelPost.getSelectedItem()).equals(lastPrimaryModel)) {
                    lastPrimaryModel = String.valueOf(ui.spnModelPost.getSelectedItem());
                    loading = true;
                    // Preserve explicit overrides when the post model changes.
                    if (String.valueOf(ui.spnModelComment.getSelectedItem()).equals(displayedDraft.getPostGenerationModel()))
                        select(ui.spnModelComment, lastPrimaryModel);
                    if (String.valueOf(ui.spnModelImage.getSelectedItem()).equals(displayedDraft.getPostGenerationModel()))
                        select(ui.spnModelImage, lastPrimaryModel);
                    loading = false;
                }
                invalidate();
            }
            public void onNothingSelected(AdapterView<?> parent) { invalidate(); }
        };
        ui.spnModelPost.setOnItemSelectedListener(modelListener);
        ui.spnModelComment.setOnItemSelectedListener(modelListener);
        ui.spnModelImage.setOnItemSelectedListener(modelListener);
        ui.switchDemoMode.setOnCheckedChangeListener((button, checked) -> {
            if (loading) return;
            // Switching off demo does not activate an unverified draft.
            if (checked) { prefs.setDemoMode(true); status(R.string.api_demo_active); }
            else {
                LLMConfig saved = prefs.getConfig(provider());
                if (same(saved, draft()) && prefs.isConnectionVerified(saved) && prefs.isFreeCatalogChecked(provider())) {
                    try {
                        prefs.saveConfig(provider(), saved.getApiKey(), false, saved.getPostGenerationModel(),
                                saved.getCommentClassificationModel(), saved.getImagePromptModel());
                        status(R.string.api_connected);
                    } catch (IllegalStateException error) {
                        prefs.setDemoMode(true);
                        loading = true;
                        ui.switchDemoMode.setChecked(true);
                        loading = false;
                        status(R.string.api_storage_error);
                    }
                } else {
                    prefs.setDemoMode(true);
                    loading = true;
                    ui.switchDemoMode.setChecked(true);
                    loading = false;
                    status(R.string.api_save_to_activate);
                }
            }
            if (fragment instanceof SettingsFragment) ((SettingsFragment) fragment).refreshAccountDisplay();
        });
        ui.btnValidateApiKey.setOnClickListener(v -> refresh());
        ui.btnSaveApiKey.setOnClickListener(v -> connectAndSave());
        ui.btnToggleAdvanced.setOnClickListener(v -> {
            boolean show = ui.advancedUsage.getVisibility() != View.VISIBLE;
            ui.advancedUsage.setVisibility(show ? View.VISIBLE : View.GONE);
            if(show)refreshUsage();
            ui.btnToggleAdvanced.setText(show ? R.string.api_advanced_open : R.string.api_advanced_closed);
        });
        ui.tvGetApiKeyLink.setOnClickListener(v -> {
            try { fragment.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ApiProvider.keyUrl(provider())))); }
            catch (RuntimeException e) { status(R.string.message_unable_to_open_the_browser); }
        });
    }

    private String provider() {
        return ui.rbGroq.isChecked() ? LLMConfig.PROVIDER_GROQ
                : ui.rbOpenRouter.isChecked() ? LLMConfig.PROVIDER_OPENROUTER : LLMConfig.PROVIDER_GEMINI;
    }

    private void loadProvider() {
        loading = true;
        LLMConfig config = prefs.getConfig(provider());
        ui.etApiKey.setText(config.getApiKey());
        ui.etApiKey.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        List<String> models = new ArrayList<>(prefs.getCachedModels(provider()));
        // The cache is already filtered against the supported catalog. Do not append
        // unavailable defaults or saved models after the account catalog has been fetched.
        setModels(models, config);
        ui.tvGetApiKeyLink.setText(fragment.getString(R.string.api_get_key, provider()));
        verified = prefs.isConnectionVerified(config) ? config : null;
        status(prefs.isActiveConfig(draft()) ? R.string.api_connected
                : verified == null ? R.string.api_not_checked : R.string.api_saved_checked);
        loading = false;
    }

    private void setModels(List<String> models, LLMConfig config) {
        for (Spinner spinner : Arrays.asList(ui.spnModelPost, ui.spnModelComment, ui.spnModelImage)) {
            ArrayAdapter<String> adapter = new ArrayAdapter<>(fragment.requireContext(), android.R.layout.simple_spinner_item, models);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
        }
        select(ui.spnModelPost, config.getPostGenerationModel());
        select(ui.spnModelComment, config.getCommentClassificationModel());
        select(ui.spnModelImage, config.getImagePromptModel());
        lastPrimaryModel = String.valueOf(ui.spnModelPost.getSelectedItem());
        // Spinner callbacks can arrive after loading ends, even without a user edit.
        displayedDraft = draft();
    }

    private void select(Spinner spinner, String model) {
        for (int i = 0; i < spinner.getCount(); i++) if (model.equals(spinner.getItemAtPosition(i))) { spinner.setSelection(i); return; }
    }

    private LLMConfig draft() {
        return new LLMConfig(provider(), ui.etApiKey.getText() == null ? "" : ui.etApiKey.getText().toString().trim(),
                ui.switchDemoMode.isChecked(), 0, 0, String.valueOf(ui.spnModelPost.getSelectedItem()),
                String.valueOf(ui.spnModelComment.getSelectedItem()), String.valueOf(ui.spnModelImage.getSelectedItem()));
    }

    private boolean same(LLMConfig a, LLMConfig b) {
        return a != null && a.getProvider().equals(b.getProvider()) && a.getApiKey().equals(b.getApiKey())
                && a.getPostGenerationModel().equals(b.getPostGenerationModel())
                && a.getCommentClassificationModel().equals(b.getCommentClassificationModel())
                && a.getImagePromptModel().equals(b.getImagePromptModel());
    }

    private void invalidate() {
        if (loading || busy) return;
        LLMConfig current = draft();
        if (same(displayedDraft, current)) return;
        displayedDraft = current;
        if (!same(verified, current)) { verified = null; status(R.string.api_not_checked); }
    }

    private void status(int resource) { ui.tvApiKeyStatus.setVisibility(View.VISIBLE); ui.tvApiKeyStatus.setText(resource); }

    private void busy(boolean value) {
        busy = value;
        for (View view : Arrays.asList(ui.rbGemini, ui.rbGroq, ui.rbOpenRouter, ui.etApiKey, ui.spnModelPost,
                ui.spnModelComment, ui.spnModelImage, ui.switchDemoMode, ui.btnToggleAdvanced,
                ui.btnValidateApiKey, ui.btnSaveApiKey)) view.setEnabled(!value);
    }

    private void refresh() {
        LLMConfig config = draft();
        if (config.getApiKey().isEmpty()) { status(R.string.api_enter_key); return; }
        busy(true); status(R.string.api_refreshing);
        executor.execute(() -> {
            try {
                List<String> models = service.fetchModels(config.getProvider(), config.getApiKey());
                prefs.cacheModels(config.getProvider(), models);
                main.post(() -> { if (alive()) { busy(false); loading = true; setModels(models, config); loading = false;
                    if (!same(verified, draft())) verified = null;
                    status(prefs.isActiveConfig(draft()) && !ui.switchDemoMode.isChecked()
                            ? R.string.api_connected : R.string.api_key_checked); } });
            } catch (IOException | RuntimeException e) { error(e); }
        });
    }

    private void connectAndSave() {
        LLMConfig config = draft();
        if (config.getApiKey().isEmpty()) { status(R.string.api_enter_key); return; }
        config.setDemoMode(false);
        verified = null; busy(true); status(R.string.api_connecting);
        executor.execute(() -> {
            try {
                service.validate(config);
                // This flag describes the checked model catalog, not the account's billing plan.
                prefs.saveVerifiedConfig(config, true);
                main.post(() -> { if (alive()) {
                    busy(false); verified = config; loading = true;
                    ui.switchDemoMode.setChecked(false); loading = false;
                    status(R.string.api_connected);refreshUsage();
                    if (fragment instanceof SettingsFragment) ((SettingsFragment) fragment).refreshAccountDisplay();
                } });
            } catch (IOException | RuntimeException e) { error(e); }
        });
    }

    private void error(Exception e) {
        int code = e instanceof ApiConnectionService.Failure ? ((ApiConnectionService.Failure)e).status : 0;
        int message = code == 402 ? R.string.api_billing_error : code == 400 ? R.string.api_request_error : code == -4 ? R.string.api_unexpected_charge : code == 401 || code == 403 ? R.string.api_auth_error : code == 429 ? R.string.api_quota_error
                : code == 404 || code == -3 ? R.string.api_model_error : code == -2 ? R.string.api_response_error
                : e instanceof IllegalStateException ? R.string.api_storage_error : R.string.api_network_error;
        long retry = e instanceof ApiConnectionService.Failure ? ((ApiConnectionService.Failure)e).retryAfterSeconds : -1;
        main.post(() -> { if (alive()) { busy(false); status(message);refreshUsage();
            if (code == 429 && retry >= 0) ui.tvApiKeyStatus.append("\n" + fragment.getString(R.string.api_retry_after, retry));
        } });
    }

    private void refreshUsage(){if(fragment instanceof SettingsFragment)((SettingsFragment)fragment).refreshUsage();}
    private boolean alive() { return !closed && fragment.isAdded(); }
    void close() { closed = true; executor.shutdownNow(); service.cancel(); main.removeCallbacksAndMessages(null); }
}
