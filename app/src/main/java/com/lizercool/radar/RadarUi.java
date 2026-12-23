package com.lizercool.radar;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Native v02 design system. All content helpers append to their parent. */
public final class RadarUi {
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    public final Activity activity;
    public final Context context;
    public final boolean dark;
    public final int canvas, surface, ink, muted, accent, onAccent, tonal, line, positive, danger;
    private final int inactive, dangerBg, goodBg, warnBg, warnInk;
    private final Typeface sans = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface strong = Typeface.create("sans-serif", Typeface.BOLD);
    private final Typeface mono = Typeface.MONOSPACE;
    private ScrollView previousScroll;
    private int previousTab=-2;

    public RadarUi(Activity a) { this(a, "system"); }
    public RadarUi(Activity a, String themeMode) {
        activity = a;
        boolean system = (a.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        dark = "dark".equals(themeMode) || (!"light".equals(themeMode) && system);
        context = new ContextThemeWrapper(a, dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        canvas = color("#F7F7FA","#15141B"); surface = color("#FFFFFF","#201E29");
        ink = color("#252331","#F1EFF5"); muted = color("#625E70","#BAB4C8");
        accent = color("#6547BC","#C6B6FB"); onAccent = color("#FFFFFF","#261C3F");
        tonal = color("#EEE9FD","#302A42"); line = color("#DCD9E3","#393543");
        positive = color("#215F4C","#9DDBBD"); danger = color("#923C50","#F1ABBA");
        inactive = color("#EFEDF4","#2C2836"); dangerBg = color("#F5E7EA","#39262F");
        goodBg = color("#E2F4E9","#20382F"); warnBg = color("#F6EDDF","#392D1E");
        warnInk = color("#86581A","#E6C28D");
    }
    private int color(String light, String night) { return Color.parseColor(dark ? night : light); }
    public int dp(float v) { return Math.round(v * context.getResources().getDisplayMetrics().density); }
    private int unit(int v) { return v < 0 ? v : dp(v); }
    private LinearLayout.LayoutParams lp(int w,int h) { return new LinearLayout.LayoutParams(unit(w),unit(h)); }
    private GradientDrawable shape(int fill,float radius,int border) {
        GradientDrawable d = new GradientDrawable(); d.setColor(fill); d.setCornerRadius(dp(radius));
        if (border!=0) d.setStroke(dp(1),border); return d;
    }
    private Drawable ripple(Drawable content, float r) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x33c6b6fb : 0x336547bc),
                content, shape(Color.WHITE,r,0));
    }
    private LinearLayout box(boolean vertical) {
        LinearLayout b=new LinearLayout(context);
        b.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        b.setBaselineAligned(false); return b;
    }
    private void pad(View v,int l,int t,int r,int b) {
        v.setPaddingRelative(dp(l),dp(t),dp(r),dp(b));
    }
    private TextView type(String s,float size,int color,Typeface face) {
        TextView t=new TextView(context); t.setText(s); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);
        t.setTextColor(color); t.setTypeface(face); t.setIncludeFontPadding(false);
        t.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        t.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        return t;
    }
    /** The complete page frame: OS bars, scrollable content, optional dock. */
    public LinearLayout page(String eyebrow,String title,int activeTab,IntConsumer onTab) {
        // Preserve reading position when a live status/history refresh rebuilds the same tab.
        final int readingY=(activeTab>=0 && previousTab==activeTab && previousScroll!=null)
                ? previousScroll.getScrollY() : 0;
        final LinearLayout frame=box(true);
        frame.setBackgroundColor(canvas);
        frame.setFocusableInTouchMode(true); // Do not open IME on entering a form.
        final Window win=activity.getWindow();
        win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        win.setStatusBarColor(Color.TRANSPARENT); win.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT>=29) {
            win.setStatusBarContrastEnforced(false); win.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT>=30) {
            win.setDecorFitsSystemWindows(false);
        } else {
            win.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | (dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        }
        frame.setOnApplyWindowInsetsListener((v,i)-> {
            if (Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets in=i.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(in.left,in.top,in.right,in.bottom);
            } else {
                v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                        i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            }
            return i;
        });
        // Let tall content and the brand scroll; the navigation remains reachable.
        ScrollView scroll=new ScrollView(context);
        scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        frame.addView(scroll,new LinearLayout.LayoutParams(MATCH,0,1f));
        LinearLayout centered=box(true); centered.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        scroll.addView(centered,new ScrollView.LayoutParams(MATCH,WRAP));
        // Use measured post-inset width, not nominal display metrics. This also works in split-screen.
        LinearLayout body=new LinearLayout(context) {
            @Override protected void onMeasure(int w,int h) {
                int cap=dp(640);
                int available=MeasureSpec.getMode(w)==MeasureSpec.UNSPECIFIED ? cap : MeasureSpec.getSize(w);
                super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(cap,available),MeasureSpec.EXACTLY),h);
            }
        };
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBaselineAligned(false);
        centered.addView(body,lp(MATCH,WRAP));
        pad(body,24,18,24,24);
        LinearLayout brand=box(false); brand.setGravity(Gravity.CENTER_VERTICAL);
        View mark=new RadarMark(context); mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brand.addView(mark,lp(22,22)); TextView brandName=type("LizerCool Radar",13,ink,strong);
        LinearLayout.LayoutParams brandText=lp(WRAP,WRAP); brandText.setMarginStart(dp(7));
        brand.addView(brandName,brandText); body.addView(brand,lp(MATCH,WRAP));
        gap(body,27); TextView eyebrowLabel=label(body,eyebrow); eyebrowLabel.setTextColor(accent);
        gap(body,11); TextView h=text(body,title,36,ink,true); h.setLetterSpacing(-0.038f);
        h.setAccessibilityHeading(true); h.setLineSpacing(0f,1.04f);
        gap(body,19);
        if (activeTab>=0 && activeTab<4) addTabs(frame,activeTab,onTab);
        previousScroll=scroll; previousTab=activeTab;
        if(readingY>0) scroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or_,int ob) {
                scroll.removeOnLayoutChangeListener(this); scroll.scrollTo(0,readingY);
            }
        });
        activity.setContentView(frame);
        // PhoneWindow.getInsetsController() can dereference null decor before the first
        // setContentView. A posted callback runs after attachment, including on cold start.
        if(Build.VERSION.SDK_INT>=30)frame.post(()->{
            if(!frame.isAttachedToWindow())return;
            WindowInsetsController ctrl=frame.getWindowInsetsController();
            if(ctrl!=null){
                int flags=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark?0:flags,flags);
            }
        });
        frame.requestApplyInsets();
        return body;
    }
    private void addTabs(LinearLayout frame,int selected,IntConsumer action) {
        View rule=new View(context); rule.setBackgroundColor(line); frame.addView(rule,lp(MATCH,1));
        LinearLayout tabs=box(false); tabs.setGravity(Gravity.CENTER); pad(tabs,8,8,8,8);
        frame.addView(tabs,lp(MATCH,WRAP));
        String[] names={"Статус","Режим","История","Настройки"};
        for (int i=0;i<names.length;i++) {
            final int slot=i; final String name=names[i]; boolean current=i==selected;
            LinearLayout tab=box(true); tab.setGravity(Gravity.CENTER); pad(tab,1,6,1,6);
            tab.setMinimumHeight(dp(48)); tab.setSelected(current); tab.setFocusable(true);
            tab.setBackground(ripple(shape(current?tonal:canvas,12,0),12));
            TextView no=type("0"+(i+1),9,current?accent:muted,mono);
            TextView txt=type(name,12,current?accent:muted,strong);
            no.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            txt.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            txt.setGravity(Gravity.CENTER); tab.addView(no); tab.addView(txt);
            tab.setContentDescription(name); tab.setAccessibilityDelegate(new View.AccessibilityDelegate(){
                @Override public void onInitializeAccessibilityNodeInfo(View host,AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host,info); info.setClassName(Button.class.getName());
                }
            });
            tab.setOnClickListener(v->{if(action!=null)action.accept(slot);});
            tabs.addView(tab,new LinearLayout.LayoutParams(0,WRAP,1f));
        }
    }
    public void gap(LinearLayout p,int height) {
        View spacer=new View(context); spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        p.addView(spacer,lp(1,height));
    }
    public void divider(LinearLayout p) {
        View lineView=new View(context); lineView.setBackgroundColor(line);
        lineView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        p.addView(lineView,lp(MATCH,1));
    }
    public LinearLayout card(LinearLayout p) {
        LinearLayout c=box(true); c.setBackground(shape(surface,15,0)); pad(c,16,16,16,16);
        p.addView(c,lp(MATCH,WRAP)); return c;
    }
    public TextView text(LinearLayout p,String s,float sp,int color,boolean bold) {
        TextView t=type(s,sp,color,bold?strong:sans); p.addView(t,lp(MATCH,WRAP)); return t;
    }
    public TextView intro(LinearLayout p,String s) {
        TextView t=text(p,s,15,muted,false); t.setLineSpacing(dp(2),1.08f); return t;
    }
    public TextView body(LinearLayout p,String s) {
        TextView t=text(p,s,14,muted,false); t.setLineSpacing(dp(2),1.06f); return t;
    }
    public TextView note(LinearLayout p,String s) {
        TextView t=text(p,s,12,muted,false); t.setLineSpacing(dp(2),1.05f); return t;
    }
    public TextView label(LinearLayout p,String s) {
        TextView t=type(s,10,muted,mono); t.setLetterSpacing(0.065f);
        p.addView(t,lp(MATCH,WRAP)); return t;
    }
    public TextView stateTitle(LinearLayout p,String s) {
        TextView t=text(p,s,26,ink,true); t.setLetterSpacing(-0.03f);
        t.setAccessibilityHeading(true); return t;
    }
    public TextView pill(LinearLayout p,String s,String tone) {
        int tint=accent, fill=tonal;
        if ("positive".equals(tone)){tint=positive;fill=goodBg;}
        else if ("warning".equals(tone)){tint=warnInk;fill=warnBg;}
        else if ("danger".equals(tone)){tint=danger;fill=dangerBg;}
        TextView t=type(s,11,tint,strong); t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(shape(fill,14,0)); pad(t,11,6,12,6); t.setMinHeight(dp(28));
        GradientDrawable dot=shape(tint,4,0); dot.setBounds(0,0,dp(8),dp(8));
        t.setCompoundDrawablesRelative(dot,null,null,null); t.setCompoundDrawablePadding(dp(6));
        p.addView(t,lp(WRAP,WRAP)); return t;
    }
    public Button button(LinearLayout p,String caption,Runnable click) {
        return action(p,caption,click,accent,onAccent);
    }
    public Button secondary(LinearLayout p,String caption,Runnable click) {
        return action(p,caption,click,tonal,accent);
    }
    public Button danger(LinearLayout p,String caption,Runnable click) {
        return action(p,caption,click,dangerBg,danger);
    }
    private Button action(LinearLayout p,String caption,Runnable click,int bg,int fg) {
        Button b=new Button(context); b.setAllCaps(false); b.setText(caption);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP,15); b.setTypeface(strong);
        b.setStateListAnimator(null); b.setElevation(0); b.setBackgroundTintList(null);
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},shape(inactive,13,0));
        states.addState(new int[]{android.R.attr.state_focused},shape(bg,13,fg));
        states.addState(new int[]{},shape(bg,13,0));
        b.setBackground(ripple(states,13));
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                new int[]{muted,fg})); b.setMinHeight(dp(50)); b.setMinimumHeight(dp(50));
        b.setGravity(Gravity.CENTER); b.setLetterSpacing(0f); pad(b,12,10,12,10);
        b.setOnClickListener(v->{ if(click!=null)click.run(); }); p.addView(b,lp(MATCH,WRAP)); return b;
    }
    public void row(LinearLayout p,String key,String value) { row(p,key,value,null); }
    public void row(LinearLayout p,String key,String value,Runnable click) {
        LinearLayout r=box(false); r.setGravity(Gravity.CENTER_VERTICAL); r.setMinimumHeight(dp(click==null?39:48));
        pad(r,0,6,0,6); TextView k=type(key,13,muted,sans),v=type(value,13,ink,strong);
        v.setGravity(Gravity.END|Gravity.CENTER_VERTICAL); v.setPaddingRelative(dp(8),0,0,0);
        r.addView(k,new LinearLayout.LayoutParams(0,WRAP,1f));
        r.addView(v,new LinearLayout.LayoutParams(0,WRAP,1f));
        if(click!=null) {
            r.setForeground(ripple(null,8)); r.setOnClickListener(x->click.run()); r.setFocusable(true);
            r.setContentDescription(key+", "+value); k.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        } else { r.setScreenReaderFocusable(true); }
        p.addView(r,lp(MATCH,WRAP));
    }
    public void item(LinearLayout p,String number,String title,String detail) {
        LinearLayout r=box(false); r.setGravity(Gravity.TOP); pad(r,0,8,0,8);
        TextView n=type(number,12,accent,mono); r.addView(n,lp(34,WRAP));
        LinearLayout col=box(true); r.addView(col,new LinearLayout.LayoutParams(0,WRAP,1f));
        text(col,title,14,ink,true);
        if(detail!=null && !detail.isEmpty()) {gap(col,4);body(col,detail);}
        p.addView(r,lp(MATCH,WRAP));
    }
    public Switch toggle(LinearLayout p,String label,boolean enabled,Consumer<Boolean> changed) {
        Switch s=new Switch(context); s.setText(label); s.setTextColor(ink);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP,14); s.setTypeface(sans);
        s.setShowText(false); s.setGravity(Gravity.CENTER_VERTICAL); s.setMinHeight(dp(48));
        s.setSwitchPadding(dp(12)); s.setThumbTintList(checkedColors(accent,muted));
        s.setTrackTintList(checkedColors(tonal,line)); s.setChecked(enabled); pad(s,0,6,0,6);
        if(changed!=null)s.setOnCheckedChangeListener((b,val)->changed.accept(val));
        p.addView(s,lp(MATCH,WRAP)); return s;
    }
    private ColorStateList checkedColors(int yes,int no) {
        return new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{yes,no});
    }
    public CheckBox check(LinearLayout p,String label,boolean checked,Consumer<Boolean> changed) {
        CheckBox cb=new CheckBox(context); cb.setText(label); cb.setTextColor(ink);
        cb.setButtonTintList(checkedColors(accent,muted)); cb.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        cb.setTypeface(sans); cb.setChecked(checked); cb.setBackground(ripple(shape(tonal,12,0),12));
        cb.setGravity(Gravity.CENTER_VERTICAL); cb.setMinHeight(dp(48)); pad(cb,12,9,12,9);
        if(changed!=null)cb.setOnCheckedChangeListener((b,val)->changed.accept(val));
        p.addView(cb,lp(MATCH,WRAP)); return cb;
    }
    public EditText input(LinearLayout p,String label,String hint,int inputType) {
        TextView caption=text(p,label,13,ink,true); gap(p,7);
        EditText e=new EditText(context); e.setId(View.generateViewId()); caption.setLabelFor(e.getId());
        e.setSingleLine(true); e.setInputType(inputType); e.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        e.setTypeface(sans); e.setTextColor(ink); e.setHintTextColor(muted); e.setHint(hint);
        e.setMinHeight(dp(48)); pad(e,12,10,12,10); e.setBackgroundTintList(null);
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},shape(surface,9,accent));
        states.addState(new int[]{},shape(surface,9,line)); e.setBackground(states);
        // Registration fields include a one-time invitation: do not expose to autofill/saved hierarchy.
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setSaveEnabled(false); p.addView(e,lp(MATCH,WRAP)); return e;
    }
    private static final class RadarMark extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        RadarMark(Context context){super(context);}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c); int save=c.save(); c.scale(getWidth()/48f,getHeight()/48f);
            p.setStyle(Paint.Style.FILL); p.setColor(0xff7256df);
            c.drawRoundRect(0,0,48,48,13,13,p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.4f); p.setColor(Color.WHITE);
            c.drawArc(new RectF(10,10,38,38),0f,311f,false,p);
            c.drawArc(new RectF(17,17,31,31),0f,295f,false,p);
            c.drawLine(24f,24f,37f,11f,p); p.setStyle(Paint.Style.FILL); c.drawCircle(24,24,2.6f,p); c.restoreToCount(save);
        }
    }
}
