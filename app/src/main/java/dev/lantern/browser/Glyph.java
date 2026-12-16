package dev.lantern.browser;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

import androidx.core.graphics.PathParser;

/** Small, matching outline icons on a 24-unit grid. */
final class Glyph extends Drawable {
    static final String HELP = "M12,22a10,10 0,1 0,0,-20a10,10 0,1 0,0,20 M9,9a3,3 0,1 1,4.6,2.53Q12,12.5 12,14M12,17h.01";
    static final String BACK = "M20,12H4 M11,5L4,12L11,19";
    static final String LEFT = "M15,5L8,12L15,19";
    static final String RIGHT = "M9,5L16,12L9,19";
    static final String CLOSE = "M5,5L19,19M5,19L19,5";
    static final String PLUS = "M4,12H20M12,4V20";
    static final String SERVER = "M4,3H20Q22,3 22,5V8Q22,10 20,10H4Q2,10 2,8V5Q2,3 4,3ZM4,14H20Q22,14 22,16V19Q22,21 20,21H4Q2,21 2,19V16Q2,14 4,14ZM6,6.5h.1M6,17.5h.1M15,6.5H18M15,17.5H18";
    static final String ROUTE = "M8,5.5a2.5,2.5 0,1 1,-5,0a2.5,2.5 0,1 1,5,0M21,18.5a2.5,2.5 0,1 1,-5,0a2.5,2.5 0,1 1,5,0M8,5.5H17.5a3.25,3.25 0,0 1,0,6.5H6.5a3.25,3.25 0,0 0,0,6.5H16";
    static final String WEB = "M12,22a10,10 0,1 0,0,-20a10,10 0,1 0,0,20 M2,12H22M12,2C6,7 6,17 12,22C18,17 18,7 12,2Z";
    static final String EDIT = "M4,15L16,3Q17,2 18,3L21,6Q22,7 21,8L9,20L3,21ZM14,5L19,10M14,21H21";
    static final String DELETE = "M3,6H21M9,6V3H15V6M5,6L6,21H18L19,6M10,10V17M14,10V17";
    static final String OPEN = "M5,19L19,5M6,5H19V18";
    static final String REFRESH = "M20,10A8,8 0,1 0,19.5,16M20,4V10H14";
    static final String SWITCH = "M3,7H20L16,3M21,17H4L8,21";
    static final String HOME = "M2,11L12,3L22,11M5,9V21H10V15H14V21H19V9";
    static final String LOCK = "M5,10H19V21H5ZM8,10V7a4,4 0,0 1,8,0V10M12,14V17";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path;

    Glyph(String data, int color) {
        path = PathParser.createPathFromPathData(data);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(1.85f);
    }

    @Override public void draw(Canvas canvas) {
        canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        canvas.drawPath(path, paint);
        canvas.restore();
    }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
