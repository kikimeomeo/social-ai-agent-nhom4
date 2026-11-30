package com.tuankiet.myapplication;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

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

    private ActivityMainBinding binding;
    private final HomeFragment homeFragment = new HomeFragment();
    private final CreatePostFragment createPostFragment = new CreatePostFragment();
    private final InboxFragment inboxFragment = new InboxFragment();
    private final AnalyticsFragment analyticsFragment = new AnalyticsFragment();
    private final SettingsFragment settingsFragment = new SettingsFragment();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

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

        // Khởi động bộ quét bình luận khi app đang mở kết hợp cơ chế tự động trả lời có kiểm soát
        com.tuankiet.myapplication.util.RealSocialPublisher.startAutoCommentScanner(this);

        // Tự động kiểm tra & làm mới OAuth Token khi khởi động app (F1)
        OAuthManager.getInstance(this).autoCheckAndRefreshTokensOnStartup(new OAuthManager.OAuthCallback() {
            @Override
            public void onSuccess(SocialPlatform platform, String message) {
                if (homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment.isAdded()) settingsFragment.loadSettings();
            }

            @Override
            public void onUnverified(SocialPlatform platform, String message) {
                if (homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment.isAdded()) settingsFragment.loadSettings();
            }

            @Override
            public void onError(String errorMessage) {
                Toast.makeText(MainActivity.this, errorMessage, Toast.LENGTH_LONG).show();
                if (homeFragment.isAdded()) homeFragment.loadData();
                if (settingsFragment.isAdded()) settingsFragment.loadSettings();
            }
        });

        setupBottomNavigation();

        // Default to Home Fragment
        if (savedInstanceState == null) {
            switchFragment(homeFragment);
        }

        handleIncomingIntent(getIntent());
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
            OAuthManager.getInstance(this).handleDeepLinkCallback(data, new OAuthManager.OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    homeFragment.loadData();
                    if (settingsFragment.isAdded()) {
                        settingsFragment.loadSettings();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    Toast.makeText(MainActivity.this, errorMessage, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private void setupBottomNavigation() {
        binding.fabCenterCreate.setOnClickListener(v -> navigateToTab(R.id.nav_create));

        binding.bottomNavigation.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            if (itemId == R.id.nav_home) {
                switchFragment(homeFragment);
                return true;
            } else if (itemId == R.id.nav_create) {
                switchFragment(createPostFragment);
                return true;
            } else if (itemId == R.id.nav_inbox) {
                switchFragment(inboxFragment);
                return true;
            } else if (itemId == R.id.nav_analytics) {
                switchFragment(analyticsFragment);
                return true;
            } else if (itemId == R.id.nav_settings) {
                switchFragment(settingsFragment);
                return true;
            }
            return false;
        });
    }

    public void navigateToTab(int navItemId) {
        binding.bottomNavigation.setSelectedItemId(navItemId);
    }

    private void switchFragment(Fragment fragment) {
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction transaction = fm.beginTransaction();
        transaction.replace(R.id.fragmentContainer, fragment);
        transaction.commit();
    }
}
