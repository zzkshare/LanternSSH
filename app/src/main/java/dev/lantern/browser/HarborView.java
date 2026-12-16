package dev.lantern.browser;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

import androidx.core.graphics.PathParser;

/** Scales a small harbor illustration against the right edge of the connection card. */
final class HarborView extends View {
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap art;

    HarborView(Context context) { super(context); }

    private void shape(Canvas c, int color, String data) {
        brush.setColor(color);
        c.drawPath(PathParser.createPathFromPathData(data), brush);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (art != null) canvas.drawBitmap(art, 0, 0, null);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (width == 0 || height == 0) return;
        art = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(art);
        float w = getWidth(), h = getHeight();
        brush.setColor(0xffffffff);
        brush.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xff0f403d, 0xff115950, 0xff379c87}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, brush);
        c.save();
        float scale = Math.min(h / 207, w / 312);
        c.translate(w - 320 * scale, h - 207 * scale);
        c.scale(scale, scale);
        brush.setShader(new RadialGradient(262, 114, 112,
                0x6686ffcf, 0x00288d85, Shader.TileMode.CLAMP));
        c.drawCircle(262, 114, 112, brush);
        brush.setShader(null);
        brush.setColor(0x99baffde);
        for (int i = 0; i < 36; i++) {
            c.drawCircle(156 + (i * 47 % 166), 12 + (i * 31 % 91), i % 4 == 0 ? 1f : .52f, brush);
        }
        shape(c, 0xffa1efd0, "M213,29l1.2,4l4,1.2l-4,1.2l-1.2,4l-1.2,-4l-4,-1.2l4,-1.2Z M295,49l.9,3l3,.9l-3,.9l-.9,3l-.9,-3l-3,-.9l3,-.9Z");
        shape(c, 0xffe3ffdc, "M294,15a11,11 0,1 0,12,16a12,12 0,0 1,-12,-16");
        shape(c, 0x906bceac, "M143,144L174,131L201,139L235,117L268,132L320,102V173H143Z");
        shape(c, 0xff238374, "M159,156L186,148L210,132L259,153L287,130L320,116V177H159Z");
        shape(c, 0xff4eb59c, "M0,157H320V207H0Z");
        shape(c, 0xff268b7b, "M0,167Q150,161 220,168T320,165V207H0Z");
        shape(c, 0xff14675e, "M0,181Q132,166 231,181T320,180V207H0Z");
        shape(c, 0xff0c504b, "M0,193Q128,182 221,194T320,194V207H0Z");
        shape(c, 0x8ef2ffe2, "M235,161h40l-26,1.6ZM216,166h42l-34,2ZM232,171h35l-25,1.7ZM209,176h31l-12,1.4ZM223,185h29l-16,1.4ZM179,163h22l-19,1.5ZM273,195h26l-15,1.2Z");
        // Rocky promontory.
        shape(c, 0xff0a5148, "M205,161L225,146L239,143L258,133L275,137L281,145L307,147L320,139V173L293,169L264,162Z");
        shape(c, 0xff093f3d, "M232,161L248,151L260,153L275,140L305,158L320,155V177L289,165L265,164Z M191,167L199,160L210,167Z M278,173L284,169L296,174Z");
        shape(c, 0xff8ad8aa, "M226,146L239,140L254,132L273,134L281,141L261,138L246,144Z");
        // Lantern room, tower and stripe.
        shape(c, 0xffe9fae0, "M250,83H266L273,138L244,138Z");
        shape(c, 0xff91d3b6, "M260,83H266L273,138L261,138Z");
        shape(c, 0xfff49e63, "M249,98H268L269.8,112H247.2Z");
        shape(c, 0xffdd7d54, "M260,98H268L269.8,112H260Z");
        shape(c, 0xff103f3b, "M254,138V128a4,4 0,0 1,8,0V138Z M245,80H271L267,87H249Z M249,64H267V81H249Z M244,65L258,54L272,65Z M257,50H259V59H257Z");
        shape(c, 0xffffef97, "M252,67H264V78H252Z");
        brush.setShader(new LinearGradient(151, 72, 254, 72, 0x00fffab3, 0xaffff6af, Shader.TileMode.CLAMP));
        c.drawPath(PathParser.createPathFromPathData("M255,69L144,47V104L255,76Z"), brush);
        brush.setShader(null);
        shape(c, 0x48fff9af, "M264,69L320,57V89L264,76Z");
        brush.setShader(new RadialGradient(258, 72, 23, 0xf5fff6ac, 0x00ffe292, Shader.TileMode.CLAMP));
        c.drawCircle(258, 72, 23, brush);
        c.restore();
        brush.setColor(0xffffffff);
        brush.setShader(new LinearGradient(w - 300 * scale, 0, w - 68 * scale, 0,
                new int[]{0xff10443f, 0xdd10443f, 0x0010443f},
                new float[]{0, .43f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, brush);
        brush.setShader(null);
    }
}
