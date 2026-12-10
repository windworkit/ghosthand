package com.moonactive.jellybusters;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/** Synthetic front row that records gestures delivered by Android during the CI test. */
public class GameActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(5894);
        setContentView(new View(this) {
            private final Paint paint = new Paint();
            private int moves;
            private boolean blink;

            private void rect(Canvas canvas, int x, int y, int w, int h, int rgb) {
                paint.setColor(0xff000000 | rgb);
                canvas.drawRect(x, y, x + w, y + h, paint);
            }

            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.scale(getWidth() / 320f, getHeight() / 720f);
                canvas.drawColor(0xff897b80);
                rect(canvas,21,80,278,335,0x554639);
                rect(canvas,46,105,228,285,0x897b80);
                rect(canvas,80,170,160 - (moves % 8)*10,150,0xff0000);
                for (int i=-2;i<=2;i++) rect(canvas,141+i*54,480,38,38,0xffb760);
                for (int y : new int[] {553,607}) {
                    rect(canvas,140,y-24,40,48,0xff0000);
                    rect(canvas,150,y-7,20,14,0x101010);
                    rect(canvas,154,y-5,12,10,0xffffff);
                }
                blink = !blink;
                rect(canvas,4,50,6,6,blink ? 0x897b80 : 0x595458);
                canvas.restore();
                postInvalidateDelayed(200);
            }

            @Override public boolean onTouchEvent(MotionEvent event) {
                float x=event.getX()*320/getWidth(), y=event.getY()*720/getHeight();
                if (event.getActionMasked()==MotionEvent.ACTION_UP && x>=140 && x<=180 && y>=529 && y<=577) {
                    Log.i("JellyTestBoard", "Accepted front-row tap " + (++moves));
                    invalidate();
                }
                return true;
            }
        });
    }
}
