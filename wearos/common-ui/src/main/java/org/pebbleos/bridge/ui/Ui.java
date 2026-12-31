package org.pebbleos.bridge.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small native-view design system; no animation loop or dependency on the firmware. */
public final class Ui {
    private Ui() {}
    public static int dp(Context c,float n) { return Math.round(c.getResources().getDisplayMetrics().density*n); }
    public static GradientDrawable shape(int color,int radius,Context c) {
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,radius));return d;
    }
    public static TextView text(Context c,String value,int size,int color) {
        TextView t=new TextView(c);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setFontFeatureSettings("kern");t.setIncludeFontPadding(false);return t;
    }
    public static TextView title(Context c,String value,int size,int color) {
        TextView t=text(c,value,size,color);t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;
    }
    public static LinearLayout column(Context c) { LinearLayout l=new LinearLayout(c);l.setOrientation(LinearLayout.VERTICAL);return l; }
    public static void gap(LinearLayout l,int height) { View v=new View(l.getContext());l.addView(v,new LinearLayout.LayoutParams(1,dp(l.getContext(),height))); }
    public static void insets(Activity a,View root) {
        if(android.os.Build.VERSION.SDK_INT>=30)a.getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v,i)-> { v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i; });
        root.requestApplyInsets();
    }
}
