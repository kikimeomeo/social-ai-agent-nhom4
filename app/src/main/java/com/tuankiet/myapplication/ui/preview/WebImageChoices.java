package com.tuankiet.myapplication.ui.preview;

import android.content.*;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.*;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.*;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;

/** Small shared chooser for the create screen and full preview. */
public final class WebImageChoices {
    public static void bind(LinearLayout container, Post post, boolean readOnly, Runnable changed) {
        container.removeAllViews();
        boolean visible=post.getSelectedWebImage()!=null;
        container.setVisibility(visible?View.VISIBLE:View.GONE);
        if(!visible)return;
        Context context=container.getContext();
        if(!readOnly) {
            LinearLayout row=new LinearLayout(context);
            int index=0;
            for(WebImageOption option:post.getImageOptions()) {
                if(option==null||option.localUri==null||index>=3)continue;
                ImageView thumb=new ImageView(context);
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,dp(context,76),1);
                params.setMargins(dp(context,3),dp(context,6),dp(context,3),dp(context,6));
                thumb.setLayoutParams(params);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                thumb.setImageResource(R.drawable.bg_image_placeholder);
                thumb.setContentDescription(context.getString(R.string.web_image_choose,++index));
                thumb.setFocusable(true);thumb.setClickable(true);
                boolean selected=option.localUri.equals(post.getImageUrl());
                thumb.setSelected(selected);thumb.setAlpha(selected?1f:0.6f);
                GradientDrawable border=new GradientDrawable();border.setColor(Color.TRANSPARENT);
                border.setStroke(dp(context,selected?3:1),selected?Color.rgb(2,132,199):Color.GRAY);
                thumb.setForeground(border);
                PostIllustrationGenerator.loadIntoImageView(context,option.localUri,thumb,null);
                thumb.setOnClickListener(v -> {
                    if (!v.isEnabled()) return;
                    post.setImageUrl(option.localUri);post.setUserApproved(false);changed.run();
                });
                row.addView(thumb);
            }
            container.addView(row);
        }
        WebImageOption selected=post.getSelectedWebImage();
        TextView source=new TextView(context);
        Uri uri=Uri.parse(selected.sourceUrl==null||selected.sourceUrl.isEmpty()
                ? (selected.imageUrl==null?"":selected.imageUrl) : selected.sourceUrl);
        String host=uri.getHost();
        source.setText(context.getString(R.string.web_image_source,
                selected.provider==null?"Web":selected.provider,host==null?"":host));
        source.setTextSize(12);source.setPadding(0,dp(context,6),0,dp(context,8));
        source.setTextColor(Color.rgb(2,132,199));
        if("https".equals(uri.getScheme())||"http".equals(uri.getScheme())) {
            source.setOnClickListener(v -> {
                try { context.startActivity(new Intent(Intent.ACTION_VIEW,uri)); }
                catch(ActivityNotFoundException ignored) {
                    Toast.makeText(context,R.string.message_unable_to_open_the_browser,Toast.LENGTH_SHORT).show();
                }
            });
        }
        container.addView(source);
        if(selected.license!=null&&!selected.license.isEmpty()) {
            TextView credit=new TextView(context);
            String creator=selected.creator==null||selected.creator.isEmpty()
                    ?context.getString(R.string.web_image_unknown_creator):selected.creator;
            String license=selected.license.toUpperCase(java.util.Locale.ROOT)
                    +(selected.licenseVersion==null||selected.licenseVersion.isEmpty()?"":" "+selected.licenseVersion);
            credit.setText(context.getString(R.string.web_image_credit,creator,license));
            credit.setTextSize(12);credit.setPadding(0,0,0,dp(context,8));
            if(selected.attribution!=null&&!selected.attribution.isEmpty()) {
                TextView attribution=new TextView(context);
                attribution.setText(android.text.Html.fromHtml(selected.attribution,android.text.Html.FROM_HTML_MODE_LEGACY).toString());
                attribution.setTextSize(11);attribution.setTextIsSelectable(true);container.addView(attribution);
            }
            Uri licenseUri=Uri.parse(selected.licenseUrl==null?"":selected.licenseUrl);
            if("https".equals(licenseUri.getScheme()))credit.setOnClickListener(v -> {
                try {context.startActivity(new Intent(Intent.ACTION_VIEW,licenseUri));}
                catch(ActivityNotFoundException ignored) { }
            });
            container.addView(credit);
        }
    }
    public static void setEnabled(android.view.ViewGroup container, boolean enabled) {
        container.setEnabled(enabled);
        for (int i=0;i<container.getChildCount();i++) {
            View child=container.getChildAt(i);
            child.setEnabled(enabled);
            if (child instanceof android.view.ViewGroup) setEnabled((android.view.ViewGroup)child,enabled);
        }
    }
    private static int dp(Context context,int size) { return Math.round(size*context.getResources().getDisplayMetrics().density); }
}
