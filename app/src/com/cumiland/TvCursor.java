package com.cumiland;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import java.util.WeakHashMap;

/**
 * Downloader-artiger Mauszeiger fuer den TV:
 * - MENU-Taste schaltet den Cursor ein/aus (sichtbarer Pfeil)
 * - D-Pad bewegt ihn (Halten = schneller), OK/ENTER klickt an der Position
 * - Funktioniert ueber jedem Inhalt - Buttons, Grid-Kacheln, WebView-Links
 * Der Cursor-Modus ist optional; normale D-Pad-Navigation bleibt Standard.
 */
public class TvCursor {

    private static final int TOGGLE_KEY = KeyEvent.KEYCODE_MENU;
    private static final int SPEED = 34;          // px pro Tastendruck
    private static final int ACCEL = 4;           // Faktor bei langem Halten
    private static final long EDGE_SCROLL_MS = 350;
    private static final WeakHashMap<Activity, TvCursor> INST = new WeakHashMap<>();
    private static final WeakHashMap<Activity, EdgeScroller> SCROLLERS = new WeakHashMap<>();

    /** Scrollt den Inhalt, wenn der Cursor am Fensterrand weiter gedrueckt wird. */
    public interface EdgeScroller {
        void scrollEdge(int keyCode); // KEYCODE_DPAD_*
    }

    public static void setEdgeScroller(Activity a, EdgeScroller s) {
        if (s == null) SCROLLERS.remove(a); else SCROLLERS.put(a, s);
    }

    private final Activity activity;
    private final PointerView pointer;
    private boolean visible;
    private long lastEdgeScroll;

    private TvCursor(Activity a) {
        activity = a;
        pointer = new PointerView(a);
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        decor.addView(pointer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** dispatchKeyEvent-Hook: true = Taste wurde vom Cursor verbraucht. */
    public static boolean handleKey(Activity a, KeyEvent ev) {
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
        TvCursor c = INST.get(a);
        int code = ev.getKeyCode();
        if (code == TOGGLE_KEY || code == KeyEvent.KEYCODE_PROG_RED
                || code == KeyEvent.KEYCODE_PROG_GREEN
                || code == KeyEvent.KEYCODE_PROG_YELLOW
                || code == KeyEvent.KEYCODE_PROG_BLUE) {
            if (c == null || !c.visible) {
                TvCursor n = c != null ? c : new TvCursor(a);
                INST.put(a, n);
                n.toggle();
            } else {
                c.toggle();
            }
            return true;
        }
        if (c == null || !c.visible) return false;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                c.move(0, -step(ev)); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                c.move(0, step(ev)); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                c.move(-step(ev), 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                c.move(step(ev), 0); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                c.click(); return true;
            case KeyEvent.KEYCODE_BACK:
                c.toggle(); return true;
            default:
                return false; // Lautstaerke etc. durchlassen
        }
    }

    private static int step(KeyEvent ev) {
        return SPEED * Math.min(ACCEL, 1 + ev.getRepeatCount() / 3);
    }

    private void toggle() {
        visible = !visible;
        pointer.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            // Start in der Mitte des Fensters
            View decor = activity.getWindow().getDecorView();
            pointer.x = decor.getWidth() / 2f;
            pointer.y = decor.getHeight() / 2f;
            pointer.invalidate();
            Toast.makeText(activity, "Maus an - OK klickt, MENU/BACK aus", Toast.LENGTH_SHORT).show();
        }
    }

    private void move(int dx, int dy) {
        View decor = activity.getWindow().getDecorView();
        float nx = Math.max(0, Math.min(decor.getWidth() - 30, pointer.x + dx));
        float ny = Math.max(0, Math.min(decor.getHeight() - 30, pointer.y + dy));
        // Cursor stoesst am Rand an -> Inhalt scrollen (gedrosselt)
        int edge = 0;
        if (nx == pointer.x && dx != 0) edge = dx < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
        else if (ny == pointer.y && dy != 0) edge = dy < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
        pointer.x = nx; pointer.y = ny;
        pointer.invalidate();
        if (edge != 0) {
            EdgeScroller sc = SCROLLERS.get(activity);
            long now = SystemClock.uptimeMillis();
            if (sc != null && now - lastEdgeScroll > EDGE_SCROLL_MS) {
                lastEdgeScroll = now;
                sc.scrollEdge(edge);
            }
        }
    }

    /** Synthetischer Tap an der Cursor-Position (ActionDown + ActionUp). */
    private void click() {
        View decor = activity.getWindow().getDecorView();
        if (decor.getWidth() == 0) return;
        long now = SystemClock.uptimeMillis();
        // Hover (MOVE) zuerst - manche Seiten zeigen Menues/Player erst bei mouseover
        MotionEvent hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE,
                pointer.x, pointer.y, 0);
        hover.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        decor.dispatchTouchEvent(hover);
        hover.recycle();
        MotionEvent down = MotionEvent.obtain(now, now + 30, MotionEvent.ACTION_DOWN,
                pointer.x, pointer.y, 0);
        MotionEvent up = MotionEvent.obtain(now, now + 110, MotionEvent.ACTION_UP,
                pointer.x, pointer.y, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        decor.dispatchTouchEvent(down);
        decor.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    /** Kleiner Maus-Pfeil, immer oben gezeichnet. */
    private static class PointerView extends View {
        float x = 30, y = 30;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();

        PointerView(Activity a) {
            super(a);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            fill.setColor(0xEEFF8800);   // Cumiland-Orange
            fill.setStyle(Paint.Style.FILL);
            stroke.setColor(Color.WHITE);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3f);
            arrow.moveTo(0, 0);
            arrow.lineTo(0, 26);
            arrow.lineTo(7, 20);
            arrow.lineTo(11, 30);
            arrow.lineTo(15, 28);
            arrow.lineTo(11, 18);
            arrow.lineTo(20, 18);
            arrow.close();
            setVisibility(GONE);
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.translate(x, y);
            c.drawPath(arrow, fill);
            c.drawPath(arrow, stroke);
            c.restore();
        }
    }
}
