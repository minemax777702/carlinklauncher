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
        return new Cockpit(context);
    }

    static void resetPanel(View panel) {
        if (panel instanceof Cockpit cockpit) { cockpit.page = 0; cockpit.pressed = -1; cockpit.invalidate(); }
    }

    private static final class Cockpit extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(3);
        private final AudioManager audio;
        private int page, pressed = -1;
        private final Runnable tick = new Runnable() {
            public void run() { invalidate(); postDelayed(this,1000); }
        };
        Cockpit(Context context) {
            super(context);
            audio = context.getSystemService(AudioManager.class);
            setClickable(true);
        }
        protected void onAttachedToWindow() { super.onAttachedToWindow(); post(tick); }
        protected void onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow(); }
        private void box(android.graphics.Canvas c,float x,float y,float w,float h,float r,int color) {
            p.setColor(color);
            c.drawRoundRect(x,y,x+w,y+h,r,r,p);
        }
        private void label(android.graphics.Canvas c,String s,float x,float y,float size,int color,boolean center) {
            p.setColor(color);
            p.setTextSize(size);
            p.setTextAlign(center?android.graphics.Paint.Align.CENTER:android.graphics.Paint.Align.LEFT);
            c.drawText(s,x,y,p);
        }
        private void button(android.graphics.Canvas c,int id,String s,float x,float y,float w,float h,boolean active) {
            box(c,x,y,w,h,h/2,pressed==id?0xff80b5ec:active?0xffb5d7ff:0xff303947);
            label(c,s,x+w/2,y+h/2+9,26,active?0xff10263e:0xfff1f5ff,true);
        }
        protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            c.save();
            c.scale(getWidth()/1280f,getHeight()/720f);
            c.drawColor(0xff0c1016);
            int white=0xfff4f7ff, muted=0xffb0bfd1, blue=0xffb5d7ff;
            long now=System.currentTimeMillis();
            label(c,"CarLink",32,46,30,white,false);
            label(c,android.text.format.DateFormat.format("EEEE, d MMMM",now).toString(),182,45,24,muted,false);
            android.os.BatteryManager battery=getContext().getSystemService(android.os.BatteryManager.class);
            int percent=battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if(percent>=0 && percent<=100) label(c,percent+" %",1050,45,24,muted,false);
            label(c,android.text.format.DateFormat.format("HH:mm",now).toString(),1190,47,34,white,true);
            if(page==0 || page==1) {
                int w=page==0?754:1232;
                box(c,24,72,w,518,36,0xff192e31);
                c.save();
                c.clipRect(36,86,w+12,576);
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                for(int i=0;i<9;i++){
                    p.setStrokeWidth(12);
                    p.setColor(0xff294347);
                    c.drawLine(48,120+i*80,w,20+i*80,p);
                    c.drawLine(70+i*160,96,260+i*160,566,p);
                }
                p.setStrokeWidth(25);
                p.setColor(0xff385458);
                c.drawLine(48,480,w,190,p);
                c.restore();
                box(c,52,102,332,58,29,0xff112426);
                label(c,"Навигация  ·  макет",218,140,25,0xffa4ded2,true);
                float mid=24+w/2f;
                box(c,mid-48,212,96,96,48,blue);
                label(c,"↑",mid,282,68,0xff10263e,true);
                label(c,"Открыть карты",mid,375,42,white,true);
                label(c,"В отдельном приложении на телефоне",mid,421,24,muted,true);
                button(c,4,"Выбрать приложение",mid-177,468,354,84,true);
            }
            if(page==0 || page==2) {
                int x=page==0?794:24, w=1256-x;
                float mid=x+w/2f;
                box(c,x,72,w,518,36,0xff222333);
                label(c,"Медиаплеер",x+32,130,28,muted,false);
                box(c,mid-74,166,148,148,42,0xff504870);
                label(c,"♫",mid,268,86,0xffdfceff,true);
                label(c,audio.isMusicActive()?"Воспроизведение":"Музыка",mid,375,36,white,true);
                label(c,"Управление с телефона",mid,417,23,muted,true);
                button(c,5,"|◀",mid-198,463,112,92,false);
                button(c,6,audio.isMusicActive()?"Ⅱ":"▶",mid-64,463,128,92,true);
                button(c,7,"▶|",mid+86,463,112,92,false);
            }
            if(page==3) {
                box(c,24,72,1232,518,36,0xff19212d);
                label(c,"Телефон",72,156,40,white,false);
                label(c,"Набор номера откроется на смартфоне",72,226,28,muted,false);
                button(c,8,"Открыть набор",72,286,320,92,true);
            }
            String[] tabs={"Главная","Карты","Музыка","Телефон"};
            for(int i=0;i<4;i++) button(c,i,tabs[i],24+i*312,614,296,84,page==i);
            c.restore();
        }
        private int hit(float x,float y) {
            if(y>=0 && y<=60 && x>=0 && x<=160) return 9;
            if(y>=614 && y<=698 && x>=24 && x<1256 && (x-24)%312<296) return (int)((x-24)/312);
            if((page==0 || page==1) && y>=468 && y<=552 && Math.abs(x-(page==0?401:640))<=177) return 4;
            if((page==0 || page==2) && y>=463 && y<=555){
                float d=x-(page==0?1025:640);
                if(Math.abs(d)<=64) return 6;
                if(Math.abs(d)>=86 && Math.abs(d)<=198) return d<0?5:7;
            }
            if(page==3 && x>=72 && x<=392 && y>=286 && y<=378) return 8;
            return -1;
        }
        public boolean onTouchEvent(MotionEvent e) {
            int id=hit(e.getX()*1280/getWidth(),e.getY()*720/getHeight());
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN: pressed=id; break;
                case MotionEvent.ACTION_CANCEL: pressed=-1; break;
                case MotionEvent.ACTION_UP:
                    if(id>=0 && id==pressed) { performClick(); activate(id); }
                    pressed=-1;
                    break;
            }
            invalidate();
            return true;
        }
        public boolean performClick(){ super.performClick(); return true; }
        private void activate(int id) {
            if(id<4){ page=id; return; }
            if(id==9){
                android.content.Intent intent = new android.content.Intent(getContext(), UsbProbe.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                options.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY);
                try { getContext().startActivity(intent, options.toBundle()); }
                catch (RuntimeException error) { android.util.Log.w("CarLink", "USB screen unavailable", error); }
                return;
            }
            if(id==4 || id==8){
                android.content.Intent intent=id==4
                    ?new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("geo:0,0?q="))
                    :new android.content.Intent(android.content.Intent.ACTION_DIAL);
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                options.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY);
                try { getContext().startActivity(intent, options.toBundle()); }
                catch(android.content.ActivityNotFoundException ex){
                    android.widget.Toast.makeText(getContext(),"Приложение не найдено",android.widget.Toast.LENGTH_SHORT).show();
                }
                return;
            }
            int key=id==5?KeyEvent.KEYCODE_MEDIA_PREVIOUS:id==6?KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:KeyEvent.KEYCODE_MEDIA_NEXT;
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,key));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,key));
        }
    }
}
