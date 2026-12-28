package ru.knigotor;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

/** Local title page while artwork is unavailable. Never stored in the image cache. */
final class BookJacket extends Drawable {
    private static final int[][] INKS = {
            {0xff224558, 0xff89bec3, 0xffe6c679}, {0xff733b32, 0xffcb7352, 0xffffce82},
            {0xff314738, 0xff81a478, 0xfff0cc85}, {0xff403551, 0xffa990bd, 0xfffad4ac},
            {0xff2e3c64, 0xff758dcc, 0xffffc67a}, {0xff633344, 0xffbf8197, 0xffffddac},
            {0xff1a4948, 0xff77ada4, 0xffffcd82}, {0xff504132, 0xffc28d58, 0xfffbe0ad}
    };
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final StaticLayout title;
    private final int[] colors;
    private final int design;

    BookJacket(String name, String author) {
        int seed = 31 * name.hashCode() + author.hashCode();
        colors = INKS[Math.floorMod(seed, INKS.length)];
        design = Math.floorMod(seed >> 8, 3);
        TextPaint letters = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        letters.setColor(0xfffff4d8);
        letters.setTypeface(Typeface.create("serif", Typeface.BOLD));
        letters.setTextSize(name.length() > 19 ? 14 : 16);
        title = StaticLayout.Builder.obtain(name, 0, name.length(), letters, 92)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false)
                .setEllipsize(TextUtils.TruncateAt.END).setMaxLines(3).build();
    }

    @Override public int getIntrinsicWidth() { return 116; }
    @Override public int getIntrinsicHeight() { return 164; }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / 116f, bounds.height() / 164f);
        canvas.clipRect(0, 0, 116, 164);
        ink.setColor(colors[0]);
        canvas.drawRect(0, 0, 116, 164, ink);
        ink.setColor(colors[2]);
        canvas.drawRect(40, 14, 81, 16, ink);
        canvas.save();
        canvas.translate(14, 54 - title.getHeight() / 2f);
        title.draw(canvas);
        canvas.restore();
        if (design == 0) {
            canvas.drawCircle(78, 110, 17, ink);
            ink.setColor(colors[1]);
            canvas.drawCircle(23, 195, 79, ink);
            canvas.drawCircle(110, 186, 58, ink);
            ink.setColor(0x66000000);
            canvas.drawCircle(87, 206, 67, ink);
        } else if (design == 1) {
            canvas.drawCircle(60, 127, 34, ink);
            ink.setColor(colors[0]);
            canvas.drawCircle(60, 127, 24, ink);
            ink.setColor(colors[1]);
            canvas.drawCircle(60, 127, 13, ink);
            for (int y = 132; y < 164; y += 7) canvas.drawRect(0, y, 116, y + 3, ink);
        } else {
            canvas.drawCircle(34, 111, 14, ink);
            canvas.rotate(-30, 60, 141);
            ink.setColor(colors[1]);
            canvas.drawRect(-30, 128, 150, 191, ink);
            ink.setColor(colors[0]);
            canvas.drawRect(-30, 139, 150, 145, ink);
            canvas.rotate(30, 60, 141);
        }
        ink.setColor(0x33000000);
        canvas.drawRect(0, 0, 8, 164, ink);
        ink.setColor(0x36ffffff);
        canvas.drawRect(8, 0, 10, 164, ink);
        canvas.restore();
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
