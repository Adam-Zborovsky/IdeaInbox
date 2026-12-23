package app.ideainbox.capture;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

final class UiTheme {
    static final int BG_CANVAS = 0xFF031914;
    static final int BG_ELEVATED = 0xFF07261F;
    static final int BG_CARD = 0xFF092E25;
    static final int BG_CARD_ALT = 0xFF0E3B30;
    static final int BG_INPUT = 0xFF052019;
    static final int STROKE_SUBTLE = 0xFF164B3D;
    static final int STROKE_STRONG = 0xFF28735E;

    static final int MINT = 0xFF98E6CE;
    static final int MINT_BRIGHT = 0xFFD7EEE9;
    static final int ON_MINT = 0xFF04241C;
    static final int MINT_DIM_BG = 0xFF103E32;

    static final int TEXT_PRIMARY = 0xFFE7F5F0;
    static final int TEXT_SECONDARY = 0xFF99BEB3;
    static final int TEXT_MUTED = 0xFF638A7F;

    static final int AMBER_FG = 0xFFF5CC7E;
    static final int AMBER_BG = 0xFF31240E;
    static final int AMBER_STROKE = 0xFF664B1C;

    static final int CORAL_FG = 0xFFF4958C;
    static final int CORAL_BG = 0xFF371616;
    static final int CORAL_STROKE = 0xFF6E2B2B;

    // Countdown / dismiss red (stronger than coral, clearly distinct from amber warnings)
    static final int RED_FG = 0xFFFF6B63;
    static final int RED_BG = 0xFF411212;
    static final int RED_STROKE = 0xFF9A2E2E;

    static final int BLUE_FG = 0xFF9AD4F5;
    static final int BLUE_BG = 0xFF102E3F;

    static final Typeface SANS_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface SANS_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MONO = Typeface.MONOSPACE;
    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(1.8f);

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static void applyTabularNums(TextView tv) {
        tv.setFontFeatureSettings("tnum");
    }

    @SuppressLint("ClickableViewAccessibility")
    static void attachPressScale(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (!ValueAnimator.areAnimatorsEnabled()) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(110L).setInterpolator(EASE_OUT).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).setDuration(150L).setInterpolator(EASE_OUT).start();
            }
            return false;
        });
    }

    static GradientDrawable box(Context c, int fill, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fill);
        gd.setCornerRadius(dp(c, radiusDp));
        if (strokeDp > 0f) {
            gd.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        }
        return gd;
    }

    static Drawable rippleBox(Context c, int fill, float radiusDp, int strokeColor, float strokeDp, int rippleColor) {
        GradientDrawable content = box(c, fill, radiusDp, strokeColor, strokeDp);
        GradientDrawable mask = box(c, 0xFFFFFFFF, radiusDp, 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static ImageView icon(Context c, int resId, float sizeDp, int tintColor) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(resId);
        iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        int px = dp(c, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return iv;
    }

    static View pillBadge(Context c, String label, int fg, int bg, int stroke) {
        return iconPillBadge(c, 0, label, fg, bg, stroke);
    }

    static LinearLayout iconPillBadge(Context c, int iconRes, String label, int fg, int bg, int stroke) {
        LinearLayout pill = row(c, Gravity.CENTER_VERTICAL);
        pill.setBackground(box(c, bg, 999f, stroke, stroke != 0 ? 1f : 0f));
        pill.setPadding(dp(c, iconRes != 0 ? 8 : 9), dp(c, 3.5f), dp(c, 9), dp(c, 3.5f));
        if (iconRes != 0) {
            pill.addView(icon(c, iconRes, 12.5f, fg));
            pill.addView(spacer(c, 4.5f, 1));
        }
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(11.5f);
        tv.setTypeface(SANS_MEDIUM);
        tv.setTextColor(fg);
        tv.setSingleLine(true);
        applyTabularNums(tv);
        pill.addView(tv);
        return pill;
    }

    static LinearLayout actionChip(Context c, String label, boolean primary, View.OnClickListener click) {
        return iconActionChip(c, 0, label, primary, click);
    }

    static LinearLayout iconActionChip(Context c, int iconRes, String label, boolean primary, View.OnClickListener click) {
        int fg = primary ? ON_MINT : MINT_BRIGHT;
        LinearLayout chip = row(c, Gravity.CENTER);
        chip.setBackground(rippleBox(
                c,
                primary ? MINT : BG_CARD_ALT,
                10f,
                primary ? 0 : STROKE_STRONG,
                primary ? 0f : 1f,
                primary ? 0x3304241C : 0x3398E6CE));
        chip.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 9));
        chip.setMinimumHeight(dp(c, 40));
        chip.setClickable(true);
        chip.setFocusable(true);
        attachPressScale(chip);
        chip.setOnClickListener(click);
        if (iconRes != 0) {
            chip.addView(icon(c, iconRes, 14.5f, fg));
            if (label != null && !label.isEmpty()) {
                chip.addView(spacer(c, 6, 1));
            }
        }
        if (label != null && !label.isEmpty()) {
            TextView tv = new TextView(c);
            tv.setText(label);
            tv.setTextSize(13f);
            tv.setTypeface(SANS_MEDIUM);
            tv.setTextColor(fg);
            tv.setSingleLine(true);
            applyTabularNums(tv);
            chip.addView(tv);
        }
        return chip;
    }

    static LinearLayout row(Context c, int gravity) {
        LinearLayout ll = new LinearLayout(c);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        ll.setGravity(gravity);
        return ll;
    }

    static LinearLayout col(Context c) {
        LinearLayout ll = new LinearLayout(c);
        ll.setOrientation(LinearLayout.VERTICAL);
        return ll;
    }

    static View spacer(Context c, float widthDp, float heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, widthDp), dp(c, heightDp)));
        return v;
    }

    static View flexSpacer(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    static String formatDuration(long ms) {
        if (ms <= 0) return "0:00";
        long totalSec = Math.max(1L, Math.round(ms / 1000.0));
        long min = totalSec / 60;
        long sec = totalSec % 60;
        return String.format(Locale.US, "%d:%02d", min, sec);
    }

    static String formatBytes(long bytes) {
        if (bytes <= 0) return "0 KB";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%d KB", Math.max(1L, bytes / 1024));
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    static String formatTimestamp(Context c, long ms) {
        if (ms <= 0) return "Unknown time";
        Date date = new Date(ms);
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(ms);

        String timePart = DateFormat.getTimeFormat(c).format(date);
        boolean sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR);
        boolean sameDay = sameYear && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR);
        if (sameDay) {
            return "Today · " + timePart;
        }
        Calendar yest = (Calendar) now.clone();
        yest.add(Calendar.DAY_OF_YEAR, -1);
        if (yest.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && yest.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) {
            return "Yesterday · " + timePart;
        }
        String pattern = sameYear ? "MMM d" : "MMM d, yyyy";
        return DateFormat.format(pattern, date) + " · " + timePart;
    }

    static String formatRelativeAgo(long ms) {
        if (ms <= 0) return "Never";
        long diffSec = Math.max(0L, (System.currentTimeMillis() - ms) / 1000L);
        if (diffSec < 15) return "Just now";
        if (diffSec < 60) return diffSec + "s ago";
        long min = diffSec / 60;
        if (min < 60) return min + "m ago";
        long hr = min / 60;
        if (hr < 24) return hr + "h ago";
        return (hr / 24) + "d ago";
    }
}
