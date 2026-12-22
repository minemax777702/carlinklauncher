package dev.carlink.launcher;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextClock;

public final class Dashboard extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(createPanel(this));
    }

    public static LinearLayout createPanel(Context context) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(0xff101419);
        TextClock clock = new TextClock(context);
        clock.setFormat24Hour("HH:mm");
        clock.setFormat12Hour("h:mm a");
        clock.setTextSize(72);
        clock.setTextColor(0xfff4f7fa);
        panel.addView(clock);
        LinearLayout controls = new LinearLayout(context);
        addKey(controls, "Назад", KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        addKey(controls, "Пуск / пауза", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        addKey(controls, "Далее", KeyEvent.KEYCODE_MEDIA_NEXT);
        panel.addView(controls);
        return panel;
    }

    private static void addKey(LinearLayout row, String title, int code) {
        Button button = new Button(row.getContext());
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(18);
        button.setOnClickListener(view -> {
            AudioManager audio = view.getContext().getSystemService(AudioManager.class);
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        });
        row.addView(button);
    }
}
