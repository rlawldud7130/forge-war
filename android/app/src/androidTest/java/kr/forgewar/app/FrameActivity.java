package kr.forgewar.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ImageView;

/** Emulator only. Shows one capture over the whole screen in place of the game. Java, because the test APK has no Kotlin library. */
public class FrameActivity extends Activity {
    private ImageView view;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = new ImageView(this);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(view);
        view.getWindowInsetsController().hide(WindowInsets.Type.systemBars());
        show(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) { show(intent); }

    private void show(Intent intent) { view.setImageBitmap(BitmapFactory.decodeFile(intent.getStringExtra("file"))); }
}
