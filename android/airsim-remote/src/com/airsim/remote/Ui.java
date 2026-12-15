package com.airsim.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small native-view design system for the remote client (MIUI dark style). */
public final class Ui {
    // Theme-dependent colors: reassigned by applyTheme(); accent/call colors are theme-independent.
    public static int BG = Color.rgb(0, 0, 0);
    public static int SURFACE = Color.rgb(28, 28, 30);
    public static int SURFACE_HIGH = Color.rgb(44, 44, 46);
    public static int BORDER = Color.rgb(56, 56, 58);
    public static int TEXT = Color.rgb(255, 255, 255);
    public static int MUTED = Color.rgb(174, 174, 178);
    public static int PAD = Color.rgb(44, 44, 46);
    public static boolean DARK = true;
    public static final int ACCENT = Color.rgb(0, 121, 255);
    public static final int SUCCESS = Color.rgb(48, 209, 88);
    public static final int BLUE = Color.rgb(10, 132, 255);
    public static final int WARNING = Color.rgb(255, 159, 10);
    public static final int DANGER = Color.rgb(255, 69, 58);
    // SIP gateway web-phone call style (phone.html).
    public static final int CALL_ANSWER = Color.rgb(37, 99, 235);
    public static final int CALL_HANGUP = Color.rgb(220, 38, 38);
    public static final int CALL_GREEN = Color.rgb(22, 163, 74);
    public static final int STATUS_GREEN = Color.rgb(34, 197, 94);
    public static final int STATUS_AMBER = Color.rgb(245, 158, 11);
    public static final int STATUS_BLUE = Color.rgb(59, 130, 246);
    public static final int STATUS_RED = Color.rgb(239, 68, 68);

    // Theme preference: system (follow system dark mode) / light / dark.
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    private static final String THEME_PREFS = "airsim_theme";
    private static final String THEME_KEY = "mode";
    private static final String SYNC_PREFS = "airsim_sync";
    private static final String SYNC_KEY = "web_sync";

    private Ui() {}

    public static String themeMode(Context context) {
        return context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
                .getString(THEME_KEY, THEME_SYSTEM);
    }

    public static void setThemeMode(Context context, String mode) {
        context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
                .edit().putString(THEME_KEY, mode).apply();
    }

    /** Whether the web-phone sync is enabled (default on): contacts and
     *  call history are shared with the web phone through the gateway. */
    public static boolean webSyncEnabled(Context context) {
        return context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
                .getBoolean(SYNC_KEY, true);
    }

    public static void setWebSyncEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(SYNC_KEY, enabled).apply();
    }

    public static boolean isDark(Context context) {
        String mode = themeMode(context);
        if (THEME_LIGHT.equals(mode)) return false;
        if (THEME_DARK.equals(mode)) return true;
        int night = context.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** Reassigns the theme-dependent colors from the saved preference (call before building UI). */
    public static void applyTheme(Context context) {
        boolean dark = isDark(context);
        DARK = dark;
        if (dark) {
            BG = Color.rgb(0, 0, 0);
            SURFACE = Color.rgb(28, 28, 30);
            SURFACE_HIGH = Color.rgb(44, 44, 46);
            BORDER = Color.rgb(56, 56, 58);
            TEXT = Color.rgb(255, 255, 255);
            MUTED = Color.rgb(174, 174, 178);
            PAD = Color.rgb(44, 44, 46);
        } else {
            BG = Color.rgb(245, 245, 247);
            SURFACE = Color.rgb(255, 255, 255);
            SURFACE_HIGH = Color.rgb(242, 242, 247);
            BORDER = Color.rgb(229, 229, 234);
            TEXT = Color.rgb(0, 0, 0);
            MUTED = Color.rgb(142, 142, 147);
            PAD = Color.rgb(217, 217, 222);
        }
    }

    /** Status/navigation bar colors + light-bar icon appearance for the current theme.
     *  Call only after setContentView (the window must be attached); failures are
     *  swallowed so a device-specific insets quirk can never crash the app. */
    public static void applySystemBarTheme(Activity activity) {
        applyTheme(activity);
        try {
            activity.getWindow().setStatusBarColor(BG);
            activity.getWindow().setNavigationBarColor(BG);
        } catch (RuntimeException ignored) {
            return;
        }
        boolean lightBars = !DARK;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController controller = activity.getWindow().getInsetsController();
                if (controller != null) {
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(lightBars ? mask : 0, mask);
                }
            } else {
                int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
                int lightFlags = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                if (lightBars) {
                    flags |= lightFlags;
                } else {
                    flags &= ~lightFlags;
                }
                activity.getWindow().getDecorView().setSystemUiVisibility(flags);
            }
        } catch (RuntimeException ignored) {
            // Device-specific insets failure: bar colors above are already applied.
        }
    }

    public static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    public static GradientDrawable rounded(int fill, int radiusDp, int stroke, int strokeDp,
                                           Context context) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radiusDp));
        if (strokeDp > 0) drawable.setStroke(dp(context, strokeDp), stroke);
        return drawable;
    }

    public static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(context, 16), dp(context, 15), dp(context, 16), dp(context, 15));
        card.setBackground(rounded(SURFACE, 24, 0, 0, context));
        return card;
    }

    public static LinearLayout pageRoot(Context context) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 28));
        return root;
    }

    public static ScrollView scroll(Context context, View content) {
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    public static TextView label(Context context, String text, float size, int color, int gravity) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(gravity);
        view.setLineSpacing(dp(context, 3), 1f);
        return view;
    }

    public static TextView title(Context context, String text) {
        TextView view = label(context, text, 28, TEXT, Gravity.START);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    public static TextView overline(Context context, String text) {
        TextView view = label(context, text, 11, MUTED, Gravity.START);
        view.setLetterSpacing(0.08f);
        return view;
    }

    public static TextView sectionTitle(Context context, String text) {
        TextView view = label(context, text, 14, MUTED, Gravity.START);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(context, 2), 0, 0, 0);
        return view;
    }

    public static TextView description(Context context, String text) {
        return label(context, text, 12, MUTED, Gravity.START);
    }

    public static TextView primaryButton(Context context, String text, int color) {
        TextView view = label(context, text, 15, Color.WHITE, Gravity.CENTER);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(context, 16), dp(context, 13), dp(context, 16), dp(context, 13));
        view.setBackground(rounded(color, 14, 0, 0, context));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    /** A circle drawn directly on canvas, used for the dialpad keys.
     *  GradientDrawable circle backgrounds lose ~6dp at the bottom on li's
     *  phone in this keypad: v12 (TextView carrying its own background) and
     *  v14 (plain View disc) were both sliced flat, pixel-identical, while
     *  the 15sp roundButton renders a perfect circle — so the cause is not
     *  the TextView. This version attacks it two ways: the disc is drawn by
     *  canvas instead of a background drawable, and it sits at the TOP of
     *  a container 8dp taller than the disc, so a bottom clip of the
     *  container cannot reach the disc either. */
    public static class CircleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public CircleView(Context context, int color) {
            super(context);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, paint);
        }
    }

    /** Small battery icon drawn on canvas, iOS-widget style: outline + fill
     *  level + nub. Green while charging, red at or below 20%, otherwise
     *  the theme text color (the same rule as the iOS widget). */
    public static class BatteryView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int percent = -1;
        private boolean charging;

        public BatteryView(Context context) {
            super(context);
            paint.setStyle(Paint.Style.FILL);
        }

        public void setLevel(int percent, boolean charging) {
            this.percent = percent;
            this.charging = charging;
            invalidate();
        }

        private int color() {
            if (charging) return SUCCESS;
            if (percent >= 0 && percent <= 20) return DANGER;
            return TEXT;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (percent < 0) return;
            float density = getResources().getDisplayMetrics().density;
            float stroke = Math.max(1.5f, density * 1.5f);
            float w = getWidth(), h = getHeight();
            float nubW = w * 0.08f;
            float bodyW = w - nubW - stroke;
            int c = color();
            paint.setColor(c);
            float nubH = h * 0.45f;
            canvas.drawRect(bodyW + stroke, (h - nubH) / 2f, w, (h + nubH) / 2f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            RectF body = new RectF(stroke / 2f, stroke / 2f,
                    bodyW + stroke / 2f, h - stroke / 2f);
            float radius = Math.min(h, bodyW) * 0.18f;
            canvas.drawRoundRect(body, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
            float fillW = (bodyW - stroke * 2)
                    * Math.max(0, Math.min(100, percent)) / 100f;
            if (fillW > 0) {
                RectF fill = new RectF(stroke + 1, stroke + 1,
                        stroke + 1 + fillW, h - stroke - 1);
                canvas.drawRoundRect(fill, radius / 2f, radius / 2f, paint);
            }
        }
    }

    /** Dialpad key: a canvas-drawn circle View behind a centered digit.
     *  The key container is 8dp taller than the 72dp disc, disc and digit
     *  pinned to the top, so a ~6dp bottom clip (measured on li's phone)
     *  stops in the empty margin instead of cutting the circle. */
    public static View padButton(Context context, String text, int diameterDp) {
        FrameLayout key = new FrameLayout(context);
        int size = dp(context, diameterDp);
        int height = dp(context, diameterDp + 8);
        key.setLayoutParams(new LinearLayout.LayoutParams(size, height));
        key.setClipChildren(false);
        FrameLayout.LayoutParams top =
                new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        key.addView(new CircleView(context, PAD), top);
        TextView digit = label(context, text, 24, TEXT, Gravity.CENTER);
        digit.setTypeface(Typeface.DEFAULT_BOLD);
        key.addView(digit, top);
        key.setClickable(true);
        key.setFocusable(true);
        return key;
    }

    /** Circular back button: a round disc with a return symbol, theme text color.
     *  The disc uses PAD (not SURFACE_HIGH) so it still reads against the
     *  background in light mode (#D9D9DE on #F5F5F7). */
    public static TextView circleBackButton(Context context) {
        TextView view = label(context, "‹", 24, TEXT, Gravity.CENTER);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setBackground(rounded(PAD, 22, 0, 0, context));
        view.setClickable(true);
        view.setFocusable(true);
        int size = dp(context, 44);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return view;
    }

    /** Circular call-action button (SIP gateway web-phone style): fixed diameter, white bold label. */
    public static TextView roundButton(Context context, String text, int color, int diameterDp) {
        TextView view = label(context, text, 15, Color.WHITE, Gravity.CENTER);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setBackground(rounded(color, diameterDp / 2, 0, 0, context));
        view.setClickable(true);
        view.setFocusable(true);
        int size = dp(context, diameterDp);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return view;
    }

    /** Floating action button: 56dp accent circle with a white "+" (new SMS).
     *  Size/position are set by the caller (FrameLayout params); this only
     *  styles the button itself. */
    public static TextView fabButton(Context context) {
        TextView view = label(context, "+", 28, Color.WHITE, Gravity.CENTER);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setBackground(rounded(ACCENT, 28, 0, 0, context));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    /** Small status dot (SIP gateway web-phone style): a solid circle of the given diameter. */
    public static View statusDot(Context context, int color, int diameterDp) {
        View dot = new View(context);
        dot.setBackground(rounded(color, diameterDp / 2, 0, 0, context));
        int size = dp(context, diameterDp);
        dot.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return dot;
    }

    public static TextView secondaryButton(Context context, String text) {
        TextView view = label(context, text, 14, TEXT, Gravity.CENTER);
        view.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        view.setBackground(rounded(SURFACE_HIGH, 14, BORDER, 1, context));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    public static TextView dangerButton(Context context, String text) {
        TextView view = secondaryButton(context, text);
        view.setTextColor(DANGER);
        return view;
    }

    /** MIUI-style confirm dialog: rounded card on a transparent window,
     *  title + message, text buttons （取消 grey, confirm red). */
    public static void confirmDialog(Activity activity, String title, String message,
                                     String confirmText, Runnable onConfirm) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(SURFACE, 24, 0, 0, activity));
        root.setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 12));
        TextView titleView = label(activity, title, 17, TEXT, Gravity.START);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titleView);
        TextView messageView = label(activity, message, 14, MUTED, Gravity.START);
        root.addView(messageView, top(activity, 8));
        LinearLayout buttons = row(activity);
        buttons.setGravity(Gravity.END);
        TextView cancel = label(activity, "取消", 15, MUTED, Gravity.CENTER);
        cancel.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setOnClickListener(ignored -> dialog.dismiss());
        TextView confirm = label(activity, confirmText, 15, DANGER, Gravity.CENTER);
        confirm.setTypeface(Typeface.DEFAULT_BOLD);
        confirm.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        confirm.setClickable(true);
        confirm.setFocusable(true);
        confirm.setOnClickListener(ignored -> {
            dialog.dismiss();
            onConfirm.run();
        });
        buttons.addView(cancel);
        buttons.addView(confirm);
        root.addView(buttons, top(activity, 14));
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.85);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    /** MIUI-style info dialog: title + message, one "知道了" button. */
    /** v32: 同步不可用时的双按钮弹窗。除了“知道了”，多一个“关闭同步”：
     *  点了就把网页电话同步开关关掉（onTurnOff 回调），再关弹窗。
     *  “知道了”只关弹窗，不动开关。 */
    public static void syncOffDialog(Activity activity, String title, String message,
                                     Runnable onTurnOff) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(SURFACE, 24, 0, 0, activity));
        root.setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 12));
        TextView titleView = label(activity, title, 17, TEXT, Gravity.START);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titleView);
        TextView messageView = label(activity, message, 14, MUTED, Gravity.START);
        root.addView(messageView, top(activity, 8));
        LinearLayout buttons = row(activity);
        buttons.setGravity(Gravity.END);
        TextView off = label(activity, "关闭同步", 15, ACCENT, Gravity.CENTER);
        off.setTypeface(Typeface.DEFAULT_BOLD);
        off.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        off.setClickable(true);
        off.setFocusable(true);
        off.setOnClickListener(ignored -> {
            if (onTurnOff != null) onTurnOff.run();
            dialog.dismiss();
        });
        buttons.addView(off);
        TextView ok = label(activity, "知道了", 15, ACCENT, Gravity.CENTER);
        ok.setTypeface(Typeface.DEFAULT_BOLD);
        ok.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        ok.setClickable(true);
        ok.setFocusable(true);
        ok.setOnClickListener(ignored -> dialog.dismiss());
        buttons.addView(ok);
        root.addView(buttons, top(activity, 14));
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.85);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    public static void infoDialog(Activity activity, String title, String message) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(SURFACE, 24, 0, 0, activity));
        root.setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 12));
        TextView titleView = label(activity, title, 17, TEXT, Gravity.START);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titleView);
        TextView messageView = label(activity, message, 14, MUTED, Gravity.START);
        root.addView(messageView, top(activity, 8));
        LinearLayout buttons = row(activity);
        buttons.setGravity(Gravity.END);
        TextView ok = label(activity, "知道了", 15, ACCENT, Gravity.CENTER);
        ok.setTypeface(Typeface.DEFAULT_BOLD);
        ok.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        ok.setClickable(true);
        ok.setFocusable(true);
        ok.setOnClickListener(ignored -> dialog.dismiss());
        buttons.addView(ok);
        root.addView(buttons, top(activity, 14));
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.85);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    /** MIUI-style input dialog: title + one input + 取消 / 保存 (blue).
     *  Empty input shows `emptyHint` as a toast and keeps the dialog open. */
    public static void inputDialog(Activity activity, String title, String hint, int inputType,
                                   String emptyHint,
                                   java.util.function.Consumer<String> onSave) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(SURFACE, 24, 0, 0, activity));
        root.setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 12));
        TextView titleView = label(activity, title, 17, TEXT, Gravity.START);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titleView);
        EditText field = input(activity, hint, inputType);
        root.addView(field, top(activity, 12));
        LinearLayout buttons = row(activity);
        buttons.setGravity(Gravity.END);
        TextView cancel = label(activity, "取消", 15, MUTED, Gravity.CENTER);
        cancel.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setOnClickListener(ignored -> dialog.dismiss());
        TextView save = label(activity, "保存", 15, ACCENT, Gravity.CENTER);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        save.setClickable(true);
        save.setFocusable(true);
        save.setOnClickListener(ignored -> {
            String text = field.getText().toString().trim();
            if (text.isEmpty()) {
                android.widget.Toast.makeText(activity, emptyHint,
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            onSave.accept(text);
        });
        buttons.addView(cancel);
        buttons.addView(save);
        root.addView(buttons, top(activity, 14));
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.85);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    /** One option row in a bottom sheet (web-phone openSheet style). */
    public static final class SheetItem {
        public final String label;
        public final boolean danger;
        public final Runnable action;

        public SheetItem(String label, boolean danger, Runnable action) {
            this.label = label;
            this.danger = danger;
            this.action = action;
        }
    }

    /** MIUI-style bottom sheet: title on top, option rows, 取消 at the bottom.
     *  Same shape as the web phone's long-press menu.
     *  v19 bug (blank sheet on li's phone): the content view had the default
     *  MATCH_PARENT params, so the window measured full-screen, and the
     *  gravity/size were set before show() and never applied. Fixed by
     *  giving the root explicit WRAP_CONTENT params, giving every row
     *  explicit full-width params, and configuring the window after show(). */
    public static void sheetDialog(Activity activity, String title,
                                   java.util.List<SheetItem> items) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SURFACE);
        float radius = dp(activity, 24);
        bg.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(0, dp(activity, 12), 0, dp(activity, 16));
        root.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView titleView = label(activity, title, 15, MUTED, Gravity.CENTER);
        root.addView(titleView, rowParams(activity));
        for (int index = 0; index < items.size(); index++) {
            SheetItem item = items.get(index);
            root.addView(divider(activity, 10));
            TextView row = label(activity, item.label, 16,
                    item.danger ? DANGER : TEXT, Gravity.CENTER);
            row.setPadding(dp(activity, 16), dp(activity, 13), dp(activity, 16), dp(activity, 13));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(ignored -> {
                dialog.dismiss();
                if (item.action != null) item.action.run();
            });
            root.addView(row, rowParams(activity));
        }
        root.addView(divider(activity, 10));
        TextView cancel = label(activity, "取消", 16, TEXT, Gravity.CENTER);
        cancel.setPadding(dp(activity, 16), dp(activity, 13), dp(activity, 16), dp(activity, 13));
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setOnClickListener(ignored -> dialog.dismiss());
        root.addView(cancel, rowParams(activity));
        dialog.setContentView(root);
        // Configure the window AFTER show(): gravity/size set before the
        // window is attached are ignored on some devices.
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** Full-width row params for sheet items (also centers the text). */
    private static LinearLayout.LayoutParams rowParams(Context context) {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static View divider(Context context, int topDp) {
        View line = new View(context);
        line.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1));
        params.topMargin = dp(context, topDp);
        line.setLayoutParams(params);
        return line;
    }

    public static EditText input(Context context, String hint, int inputType) {
        EditText view = new EditText(context);
        view.setHint(hint);
        view.setTextColor(TEXT);
        view.setHintTextColor(MUTED);
        view.setTextSize(16);
        view.setInputType(inputType);
        view.setSingleLine(true);
        view.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        view.setBackground(rounded(SURFACE_HIGH, 12, BORDER, 1, context));
        return view;
    }

    public static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    public static View dot(Context context, int color) {
        View dot = new View(context);
        dot.setBackground(rounded(color, 7, 0, 0, context));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(context, 10), dp(context, 10));
        params.rightMargin = dp(context, 8);
        dot.setLayoutParams(params);
        return dot;
    }

    public static LinearLayout.LayoutParams top(Context context, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, topDp);
        return params;
    }

    public static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    public static LinearLayout.LayoutParams weightEnd(Context context) {
        LinearLayout.LayoutParams params = weight();
        params.rightMargin = dp(context, 5);
        return params;
    }

    public static LinearLayout.LayoutParams weightStart(Context context) {
        LinearLayout.LayoutParams params = weight();
        params.leftMargin = dp(context, 5);
        return params;
    }

    public static void applySystemBars(Activity activity, View root) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return insets;
            });
        }
    }

    /** Main shell variant: root is header + content + bottom navigation bar.
     *  The keyboard inset must NOT go on the root's bottom padding, or the
     *  navigation bar (last child) rides up above the keyboard. Instead the
     *  root only takes the system bars, the navigation bar stays anchored at
     *  the bottom (covered by the keyboard), and the content area gets just
     *  enough bottom padding to end exactly at the keyboard's top edge, so
     *  a focused input inside its ScrollView can scroll into view. */
    public static void applySystemBarsAboveBottomBar(Activity activity, View root,
                                                     View content, View bottomBar) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                int overlap = ime.bottom - bars.bottom - bottomBar.getHeight();
                content.setPadding(0, 0, 0, Math.max(0, overlap));
                return insets;
            });
        }
    }

    public static void styleScrollbar(ScrollView scroll) {
        scroll.setVerticalScrollBarEnabled(false);
    }

    public static void tintClicks(View view, int color) {
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(color);
        }
    }

    public static void setClickableBackground(View view, int fill, int radius, int stroke,
                                               Context context) {
        view.setBackground(rounded(fill, radius, stroke, stroke == 0 ? 0 : 1, context));
        view.setClickable(true);
        view.setFocusable(true);
    }

    public static ColorStateList stateList(int color) {
        return ColorStateList.valueOf(color);
    }
}
