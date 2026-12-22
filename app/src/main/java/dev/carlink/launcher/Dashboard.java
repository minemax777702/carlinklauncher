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
        WidgetSetupActivity.offerInitialSetup(this);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("emulator", false)) {
            new Thread(this::serve).start();
        } else if (getSharedPreferences("wireless", MODE_PRIVATE).getString("address", null) != null
                && getSharedPreferences("wireless", MODE_PRIVATE).getBoolean("enabled", false)
                && !WifiLinkService.Companion.getActive()
                && checkSelfPermission(android.os.Build.VERSION.SDK_INT >= 33
                    ? "android.permission.NEARBY_WIFI_DEVICES" : android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startForegroundService(new android.content.Intent(this, WifiLinkService.class));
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
            format.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
            codec.start();
            Surface target = surface;
            View root = findViewById(android.R.id.content);
            new Thread(() -> readTouches(client,root)).start();
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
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
                    packet.write(data);
                    if (packet.size()>8388608) throw new IOException("Oversized AVC frame");
                    if ((info.flags & (MediaCodec.BUFFER_FLAG_CODEC_CONFIG | MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)) != 0 || packet.size()==0) continue;
                    out.writeInt(packet.size());
                    packet.writeTo(out);
                    packet.reset();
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

    static View createPanel(Context context) {
        return new CockpitPanel(context);
    }

    static void resetPanel(View panel) {
        if (panel instanceof CockpitPanel cockpit) cockpit.home();
    }
}
