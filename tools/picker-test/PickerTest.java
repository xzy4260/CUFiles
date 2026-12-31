package dev.cufiles.pickercheck;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class PickerTest extends Activity {
    private static final String CU = "com.cufiles";
    private static final String[] ROUTES = {"CUFiles", "系统默认", "应用列表"};
    private static final String[] TYPES = {"*/*", "text/*", "text/plain", "image/*", "video/*", "audio/*",
            "application/pdf", "application/zip", "application/vnd.android.package-archive"};
    private static final String[] TYPE_LABELS = {"全部文件", "所有文本", "纯文本", "图片", "视频", "音频", "PDF", "ZIP", "APK"};
    private static final String[] MODES = {"单选文件", "多选文件", "选择文件夹"};
    private static final int BASE = 600;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> work;
    private int requestNumber, route, filter, api;
    private int bg, card, ink, muted, blue, tint, success, failure, bar, tone;
    private String version, headline = "等待选择", details = "选择文件或文件夹后，在这里查看返回地址和读取结果。";
    private String pickedComponent;
    private LinearLayout content, result;
    private ScrollView scroll;
    private TextView status, report, subtitle;
    private Button copy, clear, filterButton;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            route = state.getInt("route");
            filter = state.getInt("filter");
            api = state.getInt("api");
            pickedComponent = state.getString("component");
            if (state.containsKey("details")) {
                details = state.getString("details");
                headline = state.getString("headline");
                tone = state.getInt("tone");
            }
        }
        build();
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        b.putInt("route", route);
        b.putInt("filter", filter);
        b.putInt("api", api);
        b.putString("component",pickedComponent);
        if (tone != 0 && details.length() < 40000) {
            b.putString("details", details);
            b.putString("headline", headline);
            b.putInt("tone", tone);
        }
        super.onSaveInstanceState(b);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        int y = scroll.getScrollY();
        build();
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void stopRead() {
        requestNumber++;
        if (work != null) work.cancel(true);
        work = null;
    }

    @Override protected void onDestroy() {
        stopRead();
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private void skin(Button b, int fill, int color, int radius) {
        b.setTextColor(color);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x347caaff), round(fill, radius), round(Color.WHITE, radius)));
    }

    private LinearLayout layout(boolean horizontal) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }

    private void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(gap);
        parent.addView(child, params);
    }

    private void flex(LinearLayout row, View view, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(gap));
        row.addView(view, params);
    }

    private TextView text(String s, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(dp(3), 1f);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private Button button(String label, int fill, int color, View.OnClickListener action) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(48));
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(5), dp(8), dp(5), dp(8));
        skin(b, fill, color, 14);
        b.setOnClickListener(action);
        return b;
    }

    private LinearLayout panel() {
        LinearLayout box = layout(false);
        box.setBackground(round(card, 23));
        box.setPadding(dp(17), dp(17), dp(17), dp(17));
        add(content, box, 15);
        return box;
    }

    private LinearLayout options(String[] choices, boolean routes) {
        LinearLayout strip = layout(true);
        strip.setPadding(dp(4),dp(4),dp(4),dp(4));
        strip.setBackground(round(bar, 15));
        for (int i = 0; i < choices.length; i++) {
            final int selected = i;
            Button b = button(choices[i], bar, muted, v -> {
                if (routes) route = selected; else api = selected;
                select(strip, selected);
                showRoute();
            });
            b.setTextSize(14);
            b.setMinHeight(dp(40));
            flex(strip, b, 0);
        }
        select(strip, routes ? route : api);
        return strip;
    }

    private void select(LinearLayout strip, int index) {
        for (int i = 0; i < strip.getChildCount(); i++) {
            Button b = (Button) strip.getChildAt(i);
            b.setSelected(i == index);
            skin(b, i == index ? card : Color.TRANSPARENT, i == index ? blue : muted, 11);
        }
    }

    private void showRoute() {
        if (subtitle == null) return;
        subtitle.setTextColor(route == 0 && version == null ? failure : muted);
        subtitle.setText(route == 0 ? (version == null ? "未找到 CUFiles，请安装后重试。" : "直接打开 CUFiles " + version + " 的文件选择器。")
                : route == 1 ? "由 Android 决定打开哪个选择器。" : "列出匹配本次请求的应用，点选后打开。");
    }

    @Override protected void onResume() {
        super.onResume();
        try {
            PackageInfo info = getPackageManager().getPackageInfo(CU, 0);
            version = info.versionName;
        } catch (Exception missing) { version = null; }
        showRoute();
    }

    private void build() {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xff101115 : 0xfff2f4f8;
        card = dark ? 0xff1d1f25 : Color.WHITE;
        bar = dark ? 0xff111318 : 0xffeff1f6;
        ink = dark ? 0xfff2f4fb : 0xff162237;
        muted = dark ? 0xffb0b8c7 : 0xff536277;
        blue = dark ? 0xff90baff : 0xff135ccd;
        tint = dark ? 0xff233756 : 0xffe8f0ff;
        success = dark ? 0xff5fe2a7 : 0xff08774c;
        failure = dark ? 0xffffa08e : 0xffb53224;
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets padding = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(padding.left,padding.top,padding.right,padding.bottom);
            }
            return insets;
        });
        content = layout(false);
        int sides = Math.max(dp(16), (getResources().getDisplayMetrics().widthPixels - dp(560)) / 2);
        content.setPadding(sides, dp(22), sides, dp(25));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        LinearLayout title = layout(true);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        title.addView(icon, dp(40), dp(40));
        flex(title, text("文件选择器测试", 25, ink, true), 10);
        title.addView(text("1.0", 14, muted, false));
        add(content, title, 0);

        LinearLayout config = panel();
        add(config, text("调用方式", 16, ink, true), 0);
        add(config, options(ROUTES, true), 10);
        subtitle = text("", 13, muted, false);
        add(config, subtitle, 9);
        showRoute();
        add(config, text("文件请求", 16, ink, true), 18);
        add(config, options(new String[]{"OPEN_DOCUMENT", "GET_CONTENT"}, false), 10);
        filterButton = button("", bar, ink, v -> filters());
        filterButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        filterButton.setPadding(dp(14),dp(8),dp(14),dp(8));
        showFilter();
        add(config, filterButton, 10);
        LinearLayout row = layout(true);
        flex(row, button(MODES[0], 0xff1765df, Color.WHITE, v -> launch(0)), 0);
        flex(row, button(MODES[1], 0xff1765df, Color.WHITE, v -> launch(1)), 10);
        add(config, row, 17);
        add(config, button(MODES[2], tint, blue, v -> launch(2)), 10);
        add(config, text("文件夹单独使用 OPEN_DOCUMENT_TREE。", 12, muted, false), 10);

        result = panel();
        LinearLayout heading = layout(true);
        flex(heading, text("测试结果", 18, ink, true), 0);
        copy = button("复制结果", tint, blue, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("选择器测试", headline + "\n" + details));
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this,"结果已复制",Toast.LENGTH_SHORT).show();
        });
        clear = button("清空", Color.TRANSPARENT, muted, v -> {
            stopRead();
            display("等待选择", "选择文件或文件夹后，在这里查看返回地址和读取结果。", 0, false);
            scroll.smoothScrollTo(0, 0);
        });
        copy.setTextSize(13); clear.setTextSize(13);
        heading.addView(copy, dp(84), -2); heading.addView(clear, dp(55), -2);
        add(result, heading, 0);
        status = text("", 16, muted, true);
        report = text("", 14, ink, false);
        report.setTextIsSelectable(true);
        report.setLineSpacing(dp(5), 1f);
        add(result, status, 11);
        add(result, report, 8);
        TextView hint = text("只读检查 · 每个文件最多试读 64 KiB，文件夹只列出第一层。结果保留在本次会话中。", 12, muted, false);
        hint.setPadding(dp(9),0,dp(9),0);
        add(content, hint, 14);
        setContentView(scroll);
        display(headline, details, tone, false);
    }

    private void showFilter() { filterButton.setText("类型　" + TYPE_LABELS[filter] + "   " + TYPES[filter] + "     ▾"); }

    private void filters() {
        String[] labels = new String[TYPES.length];
        for (int i=0; i<labels.length; i++) labels[i] = TYPE_LABELS[i] + "   " + TYPES[i];
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        new AlertDialog.Builder(this, dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("文件类型").setSingleChoiceItems(labels,filter,(dialog, index) -> {
                    filter=index; showFilter(); dialog.dismiss();
                }).setNegativeButton("取消",null).show();
    }

    private void display(String heading, String body, int code, boolean reveal) {
        headline=heading; details=body; tone=code;
        status.setText(heading);
        status.setTextColor(code == 1 ? success : code == -1 ? failure : blue);
        report.setText(body);
        copy.setVisibility(code != 0 ? View.VISIBLE : View.GONE);
        clear.setVisibility(code != 0 || work != null ? View.VISIBLE : View.GONE);
        if (reveal) result.post(() -> scroll.smoothScrollTo(0, Math.max(0, result.getTop()-dp(12))));
    }

    private String requestText(int mode) {
        String action = mode == 2 ? "OPEN_DOCUMENT_TREE" : api == 0 ? "OPEN_DOCUMENT" : "GET_CONTENT";
        return ROUTES[route] + " · " + MODES[mode] + "\n" + action + (mode==2 ? "" : "  " + TYPES[filter])
                + (pickedComponent==null ? "" : "\n" + pickedComponent);
    }

    private void launch(int mode) {
        stopRead();
        pickedComponent=null;
        Intent i = new Intent(mode == 2 ? Intent.ACTION_OPEN_DOCUMENT_TREE : api == 0 ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        if (mode != 2) {
            i.addCategory(Intent.CATEGORY_OPENABLE).setType(TYPES[filter]);
            if (mode == 1) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        if (route == 0) i.setClassName(CU, CU+".ui.picker.CuFilePickerActivity");
        if (route == 2) {
            PackageManager pm=getPackageManager();
            List<ResolveInfo> matches=pm.queryIntentActivities(i,PackageManager.MATCH_DEFAULT_ONLY);
            if (matches.isEmpty()) { display("没有匹配的应用",requestText(mode),-1,true); return; }
            String[] items=new String[matches.size()];
            for (int k=0;k<items.length;k++) {
                ResolveInfo r=matches.get(k);
                String label=CU.equals(r.activityInfo.packageName) ? "CUFiles" : r.loadLabel(pm).toString();
                items[k]=label+"\n"+r.activityInfo.packageName;
            }
            boolean dark=(getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
            AlertDialog dialog=new AlertDialog.Builder(this,dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("匹配的应用（"+items.length+"）")
                    .setItems(items,(box,which) -> {
                        android.content.pm.ActivityInfo a=matches.get(which).activityInfo;
                        pickedComponent=a.packageName+"/"+a.name;
                        sendRequest(i.setClassName(a.packageName,a.name),mode);
                    }).setNegativeButton("取消",null).create();
            dialog.show();
            return;
        }
        sendRequest(i,mode);
    }

    private void sendRequest(Intent i,int mode) {
        try { startActivityForResult(i, BASE + mode); }
        catch (RuntimeException e) {
            display("无法打开选择器",requestText(mode) + "\n\n" + (route == 0 ? "请确认已安装并启用 CUFiles。\n" : "") + e,-1,true);
        }
    }

    @Override protected void onActivityResult(int code, int response, Intent data) {
        super.onActivityResult(code,response,data);
        if (code < BASE || code > BASE+2) return;
        stopRead();
        int mode = code - BASE;
        final String summary = requestText(mode);
        if (response == RESULT_CANCELED) { display("已取消选择",summary + "\nRESULT_CANCELED",2,true); return; }
        if (response != RESULT_OK || data == null) {
            display("未收到有效结果",summary + "\n返回码　"+response,-1,true); return;
        }
        LinkedHashSet<Uri> distinct = new LinkedHashSet<>();
        if (data.getData()!=null) distinct.add(data.getData());
        ClipData clip = data.getClipData();
        int count=clip==null ? 0 : clip.getItemCount();
        int invalid=0;
        for (int i=0; i<count; i++) {
            Uri u = clip.getItemAt(i).getUri();
            if (u != null) distinct.add(u); else invalid++;
        }
        String header = summary + "\nRESULT_OK　·　" + distinct.size() + " 个唯一地址" +
                "\nData　" + (data.getData()==null ? "空" : "已返回") + "　 ClipData　" + count + " 项" +
                "\n返回类型　" + (data.getType()==null ? "未设置" : data.getType()) +
                "\n授权标志　" + grants(data.getFlags());
        if (distinct.isEmpty()) { display("未返回 URI",header,-1,true); return; }
        final List<Uri> items = new ArrayList<>(distinct);
        final boolean tree = mode == 2;
        final boolean multiple = mode == 1;
        final int badClip = invalid;
        final String requestedType = TYPES[filter];
        final int sequence = requestNumber;
        final boolean direct = route == 0;
        display("正在验证读取权限…",header,0,false);
        work=worker.submit(() -> {
            StringBuilder log = new StringBuilder(header);
            boolean unexpected = !multiple && items.size()!=1 || badClip>0 || direct && data.getData()==null;
            if (badClip>0) log.append("\n有 ").append(badClip).append(" 个 ClipData 项缺少 URI");
            if (!multiple && items.size()>1) log.append("\n单选请求返回了多项");
            if (direct && data.getData()==null) log.append("\nCUFiles 未返回首项地址");
            int passed=0;
            for (int i=0; i<items.size(); i++) {
                if (Thread.currentThread().isInterrupted()) return;
                Uri u=items.get(i);
                StringBuilder item = new StringBuilder();
                try {
                    if (direct && !"com.cufiles.documents".equals(u.getAuthority())) throw new IllegalStateException("非 CUFiles 提供的地址");
                    Inspector.check(getContentResolver(),u,tree,requestedType,item);
                    passed++;
                } catch (Exception ex) {
                    item.append("\n失败　").append(ex.getClass().getSimpleName()).append("  ").append(ex.getMessage());
                }
                if (log.length()<50000) log.append("\n\n").append(String.format(Locale.ROOT,"%02d",i+1)).append("   ").append(item).append("\n").append(u);
                else if (log.indexOf("其余明细")<0) log.append("\n其余明细已省略，仍会逐项检查。");
            }
            boolean ok = passed == items.size() && !unexpected;
            String title=(ok ? "验证通过" : "请检查结果") + "　" + passed + " / " + items.size();
            runOnUiThread(() -> {
                if (sequence != requestNumber || isDestroyed()) return;
                work=null;
                display(title,log.toString(),ok ? 1 : -1,true);
            });
        });
        clear.setVisibility(View.VISIBLE);
    }

    private static String grants(int flags) {
        StringBuilder b = new StringBuilder();
        if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0) b.append("读  ");
        if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0) b.append("写  ");
        if ((flags & Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)!=0) b.append("前缀  ");
        if ((flags & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)!=0) b.append("可持久化  ");
        return b.length()==0 ? "无" : b.toString().trim();
    }
}
