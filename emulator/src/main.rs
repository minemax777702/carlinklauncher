#![cfg_attr(windows, windows_subsystem = "windows")]
use eframe::egui;
use std::{io::{Read,Write},net::TcpStream,sync::{Arc,Mutex},thread};

type Frame = Arc<Mutex<Option<Vec<u8>>>>;
struct Screen {
    stats: Arc<Mutex<(u64,u64,u64,bool)>>,
    frame: Frame,
    texture: Option<egui::TextureHandle>,
    socket: TcpStream,
    pressed: bool,
}
impl eframe::App for Screen {
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
        let (bytes,frames,errors,ended) = *self.stats.lock().unwrap();
        ctx.send_viewport_cmd(egui::ViewportCommand::Title(format!("CarLink | {} KiB | Frames: {} | Errors: {} {}",bytes/1024,frames,errors,if ended {"DISCONNECTED"} else {""})));
        if let Some(rgb) = self.frame.lock().unwrap().take() {
            let image = egui::ColorImage::from_rgb([1280,720], &rgb);
            if let Some(t) = &mut self.texture {
                t.set(image, Default::default());
            } else {
                self.texture = Some(ctx.load_texture("dashboard", image, Default::default()));
            }
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            let Some(t) = &self.texture else { ui.label("Waiting for H.264"); ctx.request_repaint_after(std::time::Duration::from_millis(33)); return };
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
fn connect(wake: egui::Context) -> std::io::Result<Screen> {
    let socket = TcpStream::connect("127.0.0.1:38765")?;
    let mut source = socket.try_clone()?;
    use openh264::{decoder::Decoder, formats::YUVSource};
    let mut decoder = Decoder::new().map_err(|e| std::io::Error::other(e.to_string()))?;
    let frame: Frame = Default::default();
    let stats = Arc::new(Mutex::new((0u64,0u64,0u64,false)));
    let counters = stats.clone();
    let output = frame.clone();
    thread::spawn(move || {
        let mut pending = Vec::<u8>::new();
        let mut buf = [0u8; 65536];
        let mut zeros = 0usize;
        while let Ok(n) = source.read(&mut buf) {
            if n == 0 { break; }
            counters.lock().unwrap().0 += n as u64;
            for &byte in &buf[..n] {
                if byte == 1 && zeros >= 2 {
                    pending.truncate(pending.len() - zeros);
                    if pending.len() > 4 {
                        let decoded = decoder.decode(&pending);
                        if decoded.is_err() { counters.lock().unwrap().2 += 1; }
                        if let Ok(Some(image)) = decoded {
                            if image.dimensions() == (1280,720) {
                                let mut rgb = vec![0;1280*720*3];
                                image.write_rgb8(&mut rgb);
                                *output.lock().unwrap() = Some(rgb);
                                counters.lock().unwrap().1 += 1;
                                wake.request_repaint();
                            }
                        }
                    }
                    pending.clear();
                    pending.extend_from_slice(&[0,0,0]);
                }
                pending.push(byte);
                zeros = if byte == 0 { zeros + 1 } else { 0 };
                if pending.len() > 8388608 { counters.lock().unwrap().3 = true; return; }
            }
        }
        counters.lock().unwrap().3 = true;
    });
    Ok(Screen{stats,frame,texture:None,socket,pressed:false})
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
                match connect(ctx.clone()) {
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
