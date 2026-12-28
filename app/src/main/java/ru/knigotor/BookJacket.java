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
            {0xff1a4948, 0xff77ada4, 0xffffcd82}, {0xff504132, 0xffc28d58, 0xfffbe0ad},
            {0xff122941, 0xff4a88aa, 0xfff79766}, {0xff80284f, 0xffee8877, 0xfffce58c},
            {0xff165553, 0xff62c7ab, 0xffffac91}, {0xff42346c, 0xff8188ea, 0xffecaaa5},
            {0xff26262e, 0xffd24b47, 0xfff8ead2}, {0xff804124, 0xffdca14a, 0xffffedc2},
            {0xff0f4064, 0xff3fa5a3, 0xffffd859}, {0xff4d4825, 0xffabb55e, 0xffffb16e},
            {0xff572944, 0xffae4e76, 0xff93d4ca}, {0xff263842, 0xff80a4a8, 0xffe6f4cc}
    };
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final StaticLayout title;
    private final String byline;
    private final boolean artFirst;
    private final int[] colors;
    private final int design;

    BookJacket(String name, String author) {
        int seed = 31 * name.hashCode() + author.hashCode();
        seed ^= seed >>> 16;
        seed *= 0x7feb352d;
        seed ^= seed >>> 15;
        colors = INKS[Math.floorMod(seed, INKS.length)];
        design = (seed >>> 8) % 12;
        artFirst = (seed & 0x100000) != 0;
        ink.setTextSize(10);
        ink.setTextAlign(Paint.Align.CENTER);
        byline = TextUtils.ellipsize(author, new TextPaint(ink), 96, TextUtils.TruncateAt.END).toString();
        TextPaint letters = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        letters.setColor(0xfffff4d8);
        letters.setTypeface(Typeface.create((seed & 0x80000) == 0 ? "serif" : "sans-serif", Typeface.BOLD));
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
        canvas.save();
        if (artFirst) canvas.translate(0, 76);
        if (byline.isEmpty()) canvas.drawRect(40, 16, 81, 18, ink);
        else canvas.drawText(byline, 61, 20, ink);
        canvas.translate(15, 54 - title.getHeight() / 2f);
        title.draw(canvas);
        canvas.restore();
        canvas.save();
        if (artFirst) canvas.translate(0, -82);
        canvas.clipRect(0, 82, 116, 164);
        illustration(canvas);
        canvas.restore();
        ink.setColor(0x33000000);
        canvas.drawRect(0, 0, 8, 164, ink);
        ink.setColor(0x36ffffff);
        canvas.drawRect(8, 0, 10, 164, ink);
        canvas.restore();
    }

    private void illustration(Canvas canvas) {
        switch (design) {
            case 0: // Hills
                canvas.drawCircle(78, 110, 17, ink);
                ink.setColor(colors[1]);
                canvas.drawCircle(23, 195, 79, ink);
                canvas.drawCircle(110, 186, 58, ink);
                ink.setColor(0x66000000);
                canvas.drawCircle(87, 206, 67, ink);
                break;
            case 1: // Sunset
                canvas.drawCircle(61, 127, 34, ink);
                ink.setColor(colors[0]);
                canvas.drawRect(0, 130, 116, 164, ink);
                ink.setColor(colors[1]);
                for (int y = 132; y < 164; y += 7) canvas.drawRect(0, y, 116, y + 3, ink);
                break;
            case 2: // Peaks
                canvas.drawCircle(38, 110, 16, ink);
                canvas.rotate(45, 70, 95);
                ink.setColor(colors[1]);
                canvas.drawRect(70, 95, 175, 200, ink);
                ink.setColor(0x66000000);
                canvas.drawRect(64, 143, 169, 248, ink);
                break;
            case 3: // Sunburst
                for (int i = 0; i < 16; i++) {
                    canvas.drawRect(58, 89, 64, 112, ink);
                    canvas.rotate(22.5f, 61, 123);
                }
                ink.setColor(colors[1]);
                canvas.drawCircle(61, 123, 14, ink);
                break;
            case 4: // Staircase
                canvas.drawCircle(32, 113, 12, ink);
                ink.setColor(colors[1]);
                for (int i = 0; i < 7; i++) canvas.drawRect(18 + i * 14, 156 - i * 10, 116, 164, ink);
                break;
            case 5: // Orbit
                canvas.drawCircle(61, 123, 25, ink);
                canvas.rotate(-30, 61, 123);
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(4);
                ink.setColor(colors[1]);
                canvas.drawOval(12, 113, 110, 133, ink);
                ink.setStyle(Paint.Style.FILL);
                canvas.drawCircle(103, 105, 5, ink);
                break;
            case 6: // Leaves
                canvas.drawRect(59, 108, 63, 164, ink);
                for (int i = 0; i < 3; i++) {
                    ink.setColor(i == 0 ? colors[2] : colors[1]);
                    for (int side = -1; side <= 1; side += 2) {
                        canvas.save();
                        canvas.rotate(side * 56, 61, 119 + 20 * i);
                        canvas.drawOval(53, 84 + 20 * i, 69, 119 + 20 * i, ink);
                        canvas.restore();
                    }
                }
                break;
            case 7: // Arches
                for (int i = 0; i < 5; i++) {
                    ink.setColor(i % 2 == 0 ? colors[1] : colors[0]);
                    canvas.drawRoundRect(19 + i * 7, 89 + i * 7, 103 - i * 7, 215, 42, 42, ink);
                }
                ink.setColor(colors[2]);
                canvas.drawCircle(61, 133, 10, ink);
                break;
            case 8: // Night skyline
                canvas.drawCircle(77, 114, 22, ink);
                for (int x = 0; x < 116; x += 16) {
                    int top = 108 + (x * 7 % 39);
                    ink.setColor(colors[1]);
                    canvas.drawRect(x, top, x + 14, 164, ink);
                    ink.setColor(colors[0]);
                    for (int y = top + 5; y < 164; y += 9) canvas.drawRect(x + 4, y, x + 9, y + 4, ink);
                }
                break;
            case 9: // Diagonal bands
                canvas.rotate(33, 61, 123);
                for (int x = -6; x < 136; x += 22) {
                    ink.setColor(x == 60 ? colors[2] : colors[1]);
                    canvas.drawRect(x, 48, x + 12, 198, ink);
                }
                break;
            case 10: // Crescent
                canvas.drawCircle(54, 123, 31, ink);
                ink.setColor(colors[0]);
                canvas.drawCircle(67, 115, 27, ink);
                ink.setColor(colors[1]);
                canvas.drawCircle(77, 116, 6, ink);
                canvas.drawCircle(98, 102, 3, ink);
                canvas.drawCircle(90, 132, 3, ink);
                break;
            default: // Flower
                ink.setColor(colors[1]);
                for (int i = 0; i < 8; i++) {
                    canvas.drawOval(51, 87, 71, 123, ink);
                    canvas.rotate(45, 61, 123);
                }
                ink.setColor(colors[2]);
                canvas.drawCircle(61, 123, 12, ink);
        }
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
