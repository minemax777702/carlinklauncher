#![cfg_attr(windows, windows_subsystem = "windows")]
use eframe::egui;
use std::{io::{Read,Write},net::TcpStream,process::{Command,Stdio},sync::{Arc,Mutex},thread};

type Frame = Arc<Mutex<Option<Vec<u8>>>>;
struct Screen {
    frame: Frame,
    texture: Option<egui::TextureHandle>,
    socket: TcpStream,
    pressed: bool,
}
impl eframe::App for Screen {
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
        if let Some(rgb) = self.frame.lock().unwrap().take() {
            let image = egui::ColorImage::from_rgb([1280,720], &rgb);
            if let Some(t) = &mut self.texture {
                t.set(image, Default::default());
            } else {
                self.texture = Some(ctx.load_texture("dashboard", image, Default::default()));
            }
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            let Some(t) = &self.texture else { ui.label("Waiting for H.264"); return };
            let r = ui.add(egui::Image::new(t).fit_to_exact_size(ui.available_size()));
            let (pos,down) = ctx.input(|i| (i.pointer.latest_pos(),i.pointer.primary_down()));
            if let Some(p) = pos {
                if self.pressed || (down && r.rect.contains(p)) {
                    let action = if !down {1} else if self.pressed {2} else {0};
                    let x = ((p.x-r.rect.left())/r.rect.width()*1280.).clamp(0.,1279.) as u32;
                    let y = ((p.y-r.rect.top())/r.rect.height()*720.).clamp(0.,719.) as u32;
                    if writeln!(self.socket,"{action} {x} {y}").is_err() {
                        ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                    }
                    self.pressed = down;
                }
            }
        });
        ctx.request_repaint_after(std::time::Duration::from_millis(16));
    }
}
fn connect() -> std::io::Result<Screen> {
    let socket = TcpStream::connect("127.0.0.1:38765")?;
    let mut source = socket.try_clone()?;
    let mut command = Command::new("ffmpeg");
    #[cfg(windows)] std::os::windows::process::CommandExt::creation_flags(&mut command, 0x08000000);
    let mut decoder = command.args(["-loglevel","error","-probesize","2048","-analyzeduration","0","-flags","low_delay","-f","h264","-i","pipe:0","-vf","scale=1280:720","-pix_fmt","rgb24","-f","rawvideo","pipe:1"])
        .stdin(Stdio::piped()).stdout(Stdio::piped()).spawn() .map_err(|e| std::io::Error::new(e.kind(),format!("FFmpeg: {e}")))?;
    let mut input = decoder.stdin.take().unwrap();
    thread::spawn(move || { let _ = std::io::copy(&mut source,&mut input); });
    let frame: Frame = Default::default();
    let output = frame.clone();
    thread::spawn(move || {
        let mut reader = decoder.stdout.take().unwrap();
        loop {
            let mut rgb = vec![0;1280*720*3];
            if reader.read_exact(&mut rgb).is_err() { break }
            *output.lock().unwrap() = Some(rgb);
        }
        let _ = decoder.wait();
    });
    Ok(Screen{frame,texture:None,socket,pressed:false})
}

#[derive(Default)]
struct Launcher {
    screen: Option<Screen>,
    error: String,
}

impl eframe::App for Launcher {
    fn update(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        if let Some(screen) = &mut self.screen {
            eframe::App::update(screen,ctx,frame);
            return;
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            ui.heading("CarLink Emulator");
            ui.label("Подключите телефон и выполните команды:");
            ui.code("adb forward tcp:38765 tcp:38765");
            ui.code("adb shell am start -S -n dev.carlink.launcher/.Dashboard --ez emulator true");
            if ui.button("Подключиться").clicked() {
                match connect() {
                    Ok(screen) => self.screen = Some(screen),
                    Err(e) => self.error = format!("Ошибка подключения: {e}"),
                }
            }
            ui.label(&self.error);
        });
    }
}

fn main() -> eframe::Result {
    eframe::run_native("CarLink Emulator",Default::default(),Box::new(|_| Ok(Box::new(Launcher::default()))))
}
