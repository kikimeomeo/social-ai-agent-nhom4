package com.tuankiet.myapplication;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.Lifecycle;

import com.tuankiet.myapplication.data.OAuthManager;
import com.tuankiet.myapplication.databinding.ActivityMainBinding;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.ui.analytics.AnalyticsFragment;
import com.tuankiet.myapplication.ui.create.CreatePostFragment;
import com.tuankiet.myapplication.ui.home.HomeFragment;
import com.tuankiet.myapplication.ui.inbox.InboxFragment;
import com.tuankiet.myapplication.ui.settings.SettingsFragment;

public class MainActivity extends AppCompatActivity {

    public static final String TAG_HOME = "tab_home";
    public static final String TAG_CREATE = "tab_create";
    public static final String TAG_INBOX = "tab_inbox";
    public static final String TAG_ANALYTICS = "tab_analytics";
    public static final String TAG_SETTINGS = "tab_settings";

    public enum BackAction {
        EXIT_APP,
        NAVIGATE_HOME,
        CONFIRM_CANCEL_AI,
        CONFIRM_LEAVE_REVIEW
    }

    public static BackAction resolveBackAction(String activeTag, int createStep) {
        if (activeTag == null || TAG_HOME.equals(activeTag)) {
            return BackAction.EXIT_APP;
        }
        if (TAG_CREATE.equals(activeTag)) {
            if (createStep == 2) return BackAction.CONFIRM_CANCEL_AI;
            if (createStep == 3) return BackAction.CONFIRM_LEAVE_REVIEW;
            return BackAction.NAVIGATE_HOME;
        }
        return BackAction.NAVIGATE_HOME;
    }

    private ActivityMainBinding binding;
    private HomeFragment homeFragment;
    private CreatePostFragment createPostFragment;
    private InboxFragment inboxFragment;
    private AnalyticsFragment analyticsFragment;
    private SettingsFragment settingsFragment;
    private Fragment activeFragment;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        FragmentManager fm = getSupportFragmentManager();
        homeFragment = (HomeFragment) fm.findFragmentByTag(TAG_HOME);
        if (homeFragment == null) homeFragment = new HomeFragment();
        createPostFragment = (CreatePostFragment) fm.findFragmentByTag(TAG_CREATE);
        if (createPostFragment == null) createPostFragment = new CreatePostFragment();
        inboxFragment = (InboxFragment) fm.findFragmentByTag(TAG_INBOX);
        if (inboxFragment == null) inboxFragment = new InboxFragment();
        analyticsFragment = (AnalyticsFragment) fm.findFragmentByTag(TAG_ANALYTICS);
        if (analyticsFragment == null) analyticsFragment = new AnalyticsFragment();
        settingsFragment = (SettingsFragment) fm.findFragmentByTag(TAG_SETTINGS);
        if (settingsFragment == null) settingsFragment = new SettingsFragment();

        ViewCompat.setOnApplyWindowInsetsListener(binding.main, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0);
            return insets;
        });

        // Initialize Mock Data Repository on launch
        MockDataRepository.getInstance(this);

        // Khởi tạo kênh thông báo & xin quyền runtime POST_NOTIFICATIONS trên Android 13+ (API 33+)
        com.tuankiet.myapplication.util.NotificationHelper.requestNotificationPermissionIfNeeded(this);

        // Đăng ký đồng bộ bình luận ngầm định kỳ bằng WorkManager (CommentSyncWorker)
        com.tuankiet.myapplication.worker.CommentSyncWorker.schedulePeriodicSync(this);
        com.tuankiet.myapplication.worker.AnalyticsSyncWorker.schedule(this);

        // Khởi động bộ quét bình luận khi app đang mở kết hợp cơ chế tự động trả lời có kiểm soát
        com.tuankiet.myapplication.util.RealSocialPublisher.startAutoCommentScanner(this);

        // Tự động kiểm tra & làm mới OAuth Token khi khởi động app (F1)
        OAuthManager.getInstance(this).autoCheckAndRefreshTokensOnStartup(new OAuthManager.OAuthCallback() {
            @Override
            public void onSuccess(SocialPlatform platform, String message) {
                if (isFinishing() || isDestroyed()) return;
                if (homeFragment != null && homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment != null && settingsFragment.isAdded()) settingsFragment.loadSettings();
            }

            @Override
            public void onUnverified(SocialPlatform platform, String message) {
                if (isFinishing() || isDestroyed()) return;
                if (homeFragment != null && homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment != null && settingsFragment.isAdded()) settingsFragment.loadSettings();
            }

            @Override
            public void onError(String errorMessage) {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(MainActivity.this, getString(R.string.social_connection_error), Toast.LENGTH_LONG).show();
                if (homeFragment != null && homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment != null && settingsFragment.isAdded()) settingsFragment.loadSettings();
            }
        });

        setupBottomNavigation();
        setupBackNavigation();

        // Default to Home Fragment
        if (savedInstanceState == null) {
            switchFragment(homeFragment, TAG_HOME);
            fm.executePendingTransactions();
        } else {
            Fragment[] all = {homeFragment, createPostFragment, inboxFragment, analyticsFragment, settingsFragment};
            FragmentTransaction restoreTx = fm.beginTransaction();
            boolean needsCommit = false;
            for (Fragment f : all) {
                if (f != null && f.isAdded()) {
                    if (!f.isHidden() && activeFragment == null) {
                        activeFragment = f;
                        restoreTx.setMaxLifecycle(f, Lifecycle.State.RESUMED);
                        needsCommit = true;
                    } else {
                        restoreTx.setMaxLifecycle(f, Lifecycle.State.STARTED);
                        needsCommit = true;
                    }
                }
            }
            if (needsCommit) {
                restoreTx.commitNowAllowingStateLoss();
            }
            if (activeFragment == null) {
                switchFragment(homeFragment, TAG_HOME);
            }
        }

        handleIncomingIntent(getIntent());
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                String currentTag = getActiveTabTag();
                int createStep = (createPostFragment != null && createPostFragment.isAdded())
                        ? createPostFragment.getCurrentStep() : 1;
                BackAction action = resolveBackAction(currentTag, createStep);
                switch (action) {
                    case CONFIRM_CANCEL_AI:
                        if (createPostFragment != null && createPostFragment.isAdded()) {
                            createPostFragment.requestCancelAiGeneration();
                        }
                        break;
                    case CONFIRM_LEAVE_REVIEW:
                        if (createPostFragment != null && createPostFragment.isAdded()) {
                            createPostFragment.requestLeaveReviewStep();
                        }
                        break;
                    case NAVIGATE_HOME:
                        navigateToTab(R.id.nav_home);
                        break;
                    case EXIT_APP:
                    default:
                        setEnabled(false);
                        getOnBackPressedDispatcher().onBackPressed();
                        setEnabled(true);
                        break;
                }
            }
        });
    }

    private String getActiveTabTag() {
        if (activeFragment == homeFragment) return TAG_HOME;
        if (activeFragment == createPostFragment) return TAG_CREATE;
        if (activeFragment == inboxFragment) return TAG_INBOX;
        if (activeFragment == analyticsFragment) return TAG_ANALYTICS;
        if (activeFragment == settingsFragment) return TAG_SETTINGS;
        return TAG_HOME;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) {
            return;
        }

        long commentId = -1L;
        if (intent.hasExtra(com.tuankiet.myapplication.util.NotificationHelper.EXTRA_COMMENT_ID)) {
            commentId = intent.getLongExtra(com.tuankiet.myapplication.util.NotificationHelper.EXTRA_COMMENT_ID, -1L);
            intent.removeExtra(com.tuankiet.myapplication.util.NotificationHelper.EXTRA_COMMENT_ID);
        }

        int targetTab = intent.getIntExtra("target_tab", 0);
        if (intent.hasExtra("target_tab")) {
            intent.removeExtra("target_tab");
        }
        if (commentId > 0 && targetTab == 0) {
            targetTab = R.id.nav_inbox;
        }

        if (commentId > 0) {
            inboxFragment.openCommentByIdWhenReady(commentId);
        }
        if (targetTab != 0) {
            navigateToTab(targetTab);
        }

        if (intent.getData() != null) {
            Uri data = intent.getData();
            intent.setData(null);
            OAuthManager.getInstance(this).handleDeepLinkCallback(data, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    if (homeFragment != null && homeFragment.isAdded()) {
                        homeFragment.loadData();
                    }
                    if (settingsFragment != null && settingsFragment.isAdded()) {
                        settingsFragment.loadSettings();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(MainActivity.this, getString(R.string.social_connection_error), Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private void setupBottomNavigation() {
        binding.fabCenterCreate.setOnClickListener(v -> navigateToTab(R.id.nav_create));

        binding.bottomNavigation.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            if (itemId == R.id.nav_home) {
                switchFragment(homeFragment, TAG_HOME);
                return true;
            } else if (itemId == R.id.nav_create) {
                switchFragment(createPostFragment, TAG_CREATE);
                return true;
            } else if (itemId == R.id.nav_inbox) {
                switchFragment(inboxFragment, TAG_INBOX);
                return true;
            } else if (itemId == R.id.nav_analytics) {
                switchFragment(analyticsFragment, TAG_ANALYTICS);
                return true;
            } else if (itemId == R.id.nav_settings) {
                switchFragment(settingsFragment, TAG_SETTINGS);
                return true;
            }
            return false;
        });
    }

    public void navigateToTab(int navItemId) {
        binding.bottomNavigation.setSelectedItemId(navItemId);
    }

    private void switchFragment(Fragment fragment, String tag) {
        if (fragment == null || fragment == activeFragment) {
            return;
        }
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction transaction = fm.beginTransaction();
        if (activeFragment != null && activeFragment.isAdded()) {
            transaction.hide(activeFragment);
            transaction.setMaxLifecycle(activeFragment, Lifecycle.State.STARTED);
        }
        if (fragment.isAdded()) {
            transaction.show(fragment);
        } else {
            transaction.add(R.id.fragmentContainer, fragment, tag);
        }
        transaction.setMaxLifecycle(fragment, Lifecycle.State.RESUMED);
        transaction.commit();
        activeFragment = fragment;

        if (fragment == settingsFragment && settingsFragment.isAdded()) {
            settingsFragment.loadSettings();
        }
    }
}
