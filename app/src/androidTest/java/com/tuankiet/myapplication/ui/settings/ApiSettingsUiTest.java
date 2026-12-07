package com.tuankiet.myapplication.ui.settings;

import android.widget.RadioButton;
import android.widget.Spinner;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ApiSettingsUiTest {
    @Test public void fetchedCatalogIsNotExpandedWithUnavailableDefaultModels() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{
                activity.navigateToTab(R.id.nav_settings);activity.getSupportFragmentManager().executePendingTransactions();
                android.content.SharedPreferences stored=activity.getSharedPreferences("catalog-ui-"+java.util.UUID.randomUUID(),0);
                ApiSettingsController controller=null;
                try {
                    android.content.Context isolated=new android.content.ContextWrapper(activity) {
                        @Override public android.content.Context getApplicationContext(){return this;}
                        @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){return stored;}
                    };
                    java.lang.reflect.Constructor<com.tuankiet.myapplication.data.SecurePreferenceManager> constructor=
                        com.tuankiet.myapplication.data.SecurePreferenceManager.class.getDeclaredConstructor(android.content.Context.class);
                    constructor.setAccessible(true);
                    com.tuankiet.myapplication.data.SecurePreferenceManager prefs=constructor.newInstance(isolated);
                    // Simulate preferences written by an older APK, bypassing the new cache writer.
                    String prefix="api_v2_"+com.tuankiet.myapplication.model.LLMConfig.PROVIDER_GEMINI+"_";
                    stored.edit().putString(prefix+"models","gemini-2.5-flash\ngemini-2.5-flash-lite\ngemini-3.1-flash-lite")
                        .putString(prefix+"post","gemini-2.5-flash-lite")
                        .putString(prefix+"comment","gemini-2.5-flash")
                        .putString(prefix+"image","gemini-2.5-flash-lite").commit();
                    androidx.fragment.app.Fragment fragment=null;
                    for(androidx.fragment.app.Fragment f:activity.getSupportFragmentManager().getFragments())
                        if(f instanceof SettingsFragment)fragment=f;
                    com.tuankiet.myapplication.databinding.FragmentSettingsBinding binding=
                        com.tuankiet.myapplication.databinding.FragmentSettingsBinding.inflate(activity.getLayoutInflater());
                    controller=new ApiSettingsController(fragment,binding,prefs);controller.load();
                    for(Spinner spinner:java.util.Arrays.asList(binding.spnModelPost,binding.spnModelComment,binding.spnModelImage)) {
                        assertEquals(1,spinner.getCount());
                        assertEquals("gemini-3.1-flash-lite",String.valueOf(spinner.getSelectedItem()));
                    }
                } catch(Exception e){throw new AssertionError(e);}
                finally {if(controller!=null)controller.close();stored.edit().clear().commit();}
            });
        }
    }
    @Test public void threeTaskModelsVisibleTogetherAndDraftKeepsImageSelection() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{
                activity.navigateToTab(R.id.nav_settings);activity.getSupportFragmentManager().executePendingTransactions();
                ((RadioButton)activity.findViewById(R.id.rbGroq)).performClick();
                activity.findViewById(R.id.btnToggleAdvanced).performClick();
                Spinner image=activity.findViewById(R.id.spnModelImage);
                assertTrue(image.isShown());
                assertTrue(activity.findViewById(R.id.spnModelComment).isShown());
                assertEquals(image.getParent(),activity.findViewById(R.id.spnModelComment).getParent());
                assertEquals(image.getParent().getParent(),activity.findViewById(R.id.spnModelPost).getParent());
                Spinner post=activity.findViewById(R.id.spnModelPost);
                int different=(post.getSelectedItemPosition()+1)%post.getCount();
                image.setSelection(different);
            });
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity->{
                try {
                    androidx.fragment.app.Fragment settings=null;
                    for(androidx.fragment.app.Fragment f:activity.getSupportFragmentManager().getFragments())
                        if(f instanceof SettingsFragment)settings=f;
                    java.lang.reflect.Field field=SettingsFragment.class.getDeclaredField("apiSettings");field.setAccessible(true);
                    Object controller=field.get(settings);
                    java.lang.reflect.Method draft=controller.getClass().getDeclaredMethod("draft");draft.setAccessible(true);
                    com.tuankiet.myapplication.model.LLMConfig config=(com.tuankiet.myapplication.model.LLMConfig)draft.invoke(controller);
                    assertEquals(String.valueOf(((Spinner)activity.findViewById(R.id.spnModelImage)).getSelectedItem()),config.getImagePromptModel());
                    assertNotEquals(config.getPostGenerationModel(),config.getImagePromptModel());
                }catch(Exception e){throw new AssertionError(e);}
            });
        }
    }
    @Test public void unchangedModelCallbacksPreserveKeyCheckResult() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                ((RadioButton)activity.findViewById(R.id.rbGroq)).performClick();
                ((EditText)activity.findViewById(R.id.etApiKey)).setText("unsaved-callback-regression-test");
                Spinner model = activity.findViewById(R.id.spnModelPost);
                android.widget.TextView status = activity.findViewById(R.id.tvApiKeyStatus);
                status.setText(R.string.api_key_checked);
                model.getOnItemSelectedListener().onItemSelected(model,
                        model.getSelectedView(), model.getSelectedItemPosition(), model.getSelectedItemId());
                assertEquals(activity.getString(R.string.api_key_checked), status.getText().toString());
            });
            scenario.onActivity(activity -> assertEquals(activity.getString(R.string.api_key_checked),
                    ((android.widget.TextView)activity.findViewById(R.id.tvApiKeyStatus)).getText().toString()));
        }
    }

    @Test public void providersLoadTheirOwnModelsAndDiscardUnsavedKeyDrafts() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.advancedModels).getVisibility());
                assertEquals(android.view.View.GONE, activity.findViewById(R.id.advancedUsage).getVisibility());
                activity.findViewById(R.id.btnToggleAdvanced).performClick();
                assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.advancedModels).getVisibility());
                activity.findViewById(R.id.btnToggleAdvanced).performClick();
                ((RadioButton)activity.findViewById(R.id.rbGroq)).performClick();
                Spinner model = activity.findViewById(R.id.spnModelPost);
                assertTrue(model.getCount() >= 3);
                java.util.Set<String> groqModels = new java.util.HashSet<>();
                for (int i = 0; i < model.getCount(); i++) groqModels.add(String.valueOf(model.getItemAtPosition(i)));
                assertTrue(groqModels.contains("openai/gpt-oss-20b"));
                assertTrue(groqModels.contains("openai/gpt-oss-120b"));
                ((EditText)activity.findViewById(R.id.etApiKey)).setText("");
                activity.findViewById(R.id.btnValidateApiKey).performClick();
                assertTrue(activity.getString(R.string.api_enter_key).contentEquals(
                        ((android.widget.TextView)activity.findViewById(R.id.tvApiKeyStatus)).getText()));
                ((EditText)activity.findViewById(R.id.etApiKey)).setText("unsaved-test-value");
                ((RadioButton)activity.findViewById(R.id.rbGemini)).performClick();
                assertTrue(com.tuankiet.myapplication.model.ApiProvider.allowed("Google Gemini", String.valueOf(model.getSelectedItem())));
                assertTrue("Gemini 3.5 must be available in the initial catalog", model.getCount() >= 2);
                assertFalse("Unsaved key must not leak into another provider",
                        "unsaved-test-value".contentEquals(((EditText)activity.findViewById(R.id.etApiKey)).getText()));
                ((RadioButton)activity.findViewById(R.id.rbOpenRouter)).performClick();
                assertTrue(String.valueOf(model.getSelectedItem()).equals("openrouter/free")
                        || String.valueOf(model.getSelectedItem()).endsWith(":free"));
            });
        }
    }
}
