package dev.carlink.launcher;

import android.app.Activity;
import android.media.*;
import android.view.*;
import android.os.SystemClock;
import java.net.*;
import java.io.*;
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
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("emulator", false)) {
            new Thread(this::serve).start();
        }
    }

    private volatile ServerSocket listener;
    private volatile Socket peer;
    private volatile boolean stopped;
    private long start;

    @Override protected void onDestroy() {
        stopped = true;
        try { if (listener != null) listener.close(); } catch (IOException ignored) {}
        try { if (peer != null) peer.close(); } catch (IOException ignored) {}
        super.onDestroy();
    }

    private void serve() {
        try (ServerSocket server = new ServerSocket(38765, 1, InetAddress.getByName("127.0.0.1"))) {
            listener = server;
            while (!stopped) {
                try (Socket client = server.accept()) {
                    peer = client;
                    if (stopped) return;
                    stream(client);
                } catch (Exception e) {
                    if (!stopped) android.util.Log.w("CarLink", "Session ended", e);
                }
            }
        } catch (IOException e) {
            android.util.Log.e("CarLink", "Cannot listen", e);
        }
    }

    private void stream(Socket client) throws IOException {
        MediaCodec codec = MediaCodec.createEncoderByType("video/avc");
        Surface surface = null;
        try {
            MediaFormat format = MediaFormat.createVideoFormat("video/avc",1280,720);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE,3000000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE,30);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
            codec.start();
            Surface target = surface;
            View root = findViewById(android.R.id.content);
            new Thread(() -> readTouches(client,root)).start();
            OutputStream out = client.getOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (!stopped && !client.isClosed()) {
                runOnUiThread(() -> {
                    if (!target.isValid() || root.getWidth()==0 || root.getHeight()==0) return;
                    android.graphics.Canvas canvas = target.lockHardwareCanvas();
                    try {
                        canvas.scale(1280f/root.getWidth(),720f/root.getHeight());
                        root.draw(canvas);
                    } finally { target.unlockCanvasAndPost(canvas); }
                });
                SystemClock.sleep(33);
                int index;
                while ((index=codec.dequeueOutputBuffer(info,0))>=0) {
                    byte[] data = new byte[info.size];
                    codec.getOutputBuffer(index).get(data);
                    codec.releaseOutputBuffer(index,false);
                    out.write(data);
                }
            }
        } finally {
            if (surface != null) surface.release();
            codec.release();
        }
    }

    private void readTouches(Socket client, View root) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream()))) {
            String line;
            while ((line=reader.readLine())!=null) {
                String[] parts=line.split(" ");
                int action=Integer.parseInt(parts[0]);
                int x=Integer.parseInt(parts[1]), y=Integer.parseInt(parts[2]);
                if (action<0 || action>2 || x<0 || x>=1280 || y<0 || y>=720) continue;
                runOnUiThread(() -> {
                    long now=SystemClock.uptimeMillis();
                    if (action==0) start=now;
                    MotionEvent event=MotionEvent.obtain(start,now,action,x*root.getWidth()/1280f,y*root.getHeight()/720f,0);
                    root.dispatchTouchEvent(event);
                    event.recycle();
                });
            }
        } catch (Exception e) {
            android.util.Log.d("CarLink","Input disconnected",e);
        } finally {
            try { client.close(); } catch (IOException ignored) {}
        }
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
