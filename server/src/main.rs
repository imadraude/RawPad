use std::net::{IpAddr, UdpSocket};
use std::process;
use std::sync::atomic::AtomicBool;
#[cfg(windows)]
use std::sync::atomic::Ordering;

use ultragamepad_server::net::{run_loop, ServerConfig};
use ultragamepad_server::protocol::DEFAULT_PORT;
use ultragamepad_server::session::WATCHDOG_TIMEOUT;
use ultragamepad_server::sink::DryRunSink;

static RUNNING: AtomicBool = AtomicBool::new(true);

struct CliArgs {
    port: u16,
    name: String,
    dry_run: bool,
    show_help: bool,
}

fn default_host_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "Windows-PC".to_string())
}

fn parse_args<I: IntoIterator<Item = String>>(args: I) -> Result<CliArgs, String> {
    let mut port = DEFAULT_PORT;
    let mut name = default_host_name();
    let mut dry_run = false;
    let mut show_help = false;

    let mut iter = args.into_iter().skip(1);
    while let Some(arg) = iter.next() {
        match arg.as_str() {
            "-h" | "--help" => show_help = true,
            "--dry-run" => dry_run = true,
            "--port" => {
                let raw = iter
                    .next()
                    .ok_or_else(|| "Прапор --port вимагає номер порту (1..65535)".to_string())?;
                port = raw
                    .parse::<u16>()
                    .map_err(|_| format!("Некоректний порт '{raw}'"))?;
                if port == 0 {
                    return Err("Порт має бути в діапазоні 1..65535".to_string());
                }
            }
            "--name" => {
                let raw = iter
                    .next()
                    .ok_or_else(|| "Прапор --name вимагає назву сервера".to_string())?;
                name = raw;
            }
            other => return Err(format!("Невідомий аргумент: {other}")),
        }
    }

    Ok(CliArgs {
        port,
        name,
        dry_run,
        show_help,
    })
}

fn print_help() {
    println!(
        "ultragamepad-server v{}\n\
         Ультралегкий UDP-сервер віртуального Xbox 360 геймпада (ViGEmBus).\n\n\
         Використання:\n\
           ultragamepad-server [ПАРАМЕТРИ]\n\n\
         Параметри:\n\
           --port <1..65535>  UDP-порт (за замовчуванням {})\n\
           --name <НАЗВА>     Назва ПК у LAN-автопошуку\n\
           --dry-run          Режим без драйвера ViGEmBus (логує стан у консоль)\n\
           -h, --help         Показати цю довідку",
        env!("CARGO_PKG_VERSION"),
        DEFAULT_PORT
    );
}

fn detect_local_ip() -> Option<IpAddr> {
    let probe = UdpSocket::bind("0.0.0.0:0").ok()?;
    probe.connect("8.8.8.8:80").ok()?;
    probe.local_addr().ok().map(|addr| addr.ip())
}

#[cfg(windows)]
unsafe extern "system" fn console_ctrl_handler(ctrl_type: u32) -> windows_sys::Win32::Foundation::BOOL {
    use windows_sys::Win32::System::Console::{CTRL_BREAK_EVENT, CTRL_CLOSE_EVENT, CTRL_C_EVENT};
    match ctrl_type {
        CTRL_C_EVENT | CTRL_BREAK_EVENT | CTRL_CLOSE_EVENT => {
            RUNNING.store(false, Ordering::Relaxed);
            1
        }
        _ => 0,
    }
}

#[cfg(windows)]
fn init_windows_platform() {
    use windows_sys::Win32::System::Console::SetConsoleCtrlHandler;
    use windows_sys::Win32::System::Threading::{
        GetCurrentProcess, SetPriorityClass, HIGH_PRIORITY_CLASS,
    };
    unsafe {
        let _ = SetPriorityClass(GetCurrentProcess(), HIGH_PRIORITY_CLASS);
        let _ = SetConsoleCtrlHandler(Some(console_ctrl_handler), 1);
    }
}

fn main() {
    let cli = match parse_args(std::env::args()) {
        Ok(args) => args,
        Err(err) => {
            eprintln!("Помилка аргументів: {err}");
            eprintln!("Запустіть з --help для довідки.");
            process::exit(2);
        }
    };

    if cli.show_help {
        print_help();
        return;
    }

    #[cfg(windows)]
    init_windows_platform();

    let bind_addr = format!("0.0.0.0:{}", cli.port);
    let socket = match UdpSocket::bind(&bind_addr) {
        Ok(s) => s,
        Err(err) => {
            eprintln!("Не вдалося відкрити UDP {bind_addr}: {err}");
            eprintln!("Можливо, порт зайнятий. Спробуйте інший через --port <номер>.");
            process::exit(1);
        }
    };

    let local_ip = detect_local_ip()
        .map(|ip| ip.to_string())
        .unwrap_or_else(|| "0.0.0.0".to_string());

    println!("=== UltraGamepad Server ===");
    println!("ПК:       {}", cli.name);
    println!("Адреса:   {}:{} (UDP)", local_ip, cli.port);
    println!("Вихід:    Ctrl+C");

    let config = ServerConfig {
        port: cli.port,
        name: cli.name,
        watchdog_timeout: WATCHDOG_TIMEOUT,
    };

    let result = if cli.dry_run {
        println!("Режим:    dry-run (без віртуального контролера)");
        let mut sink = DryRunSink::new();
        run_loop(socket, &config, &mut sink, &RUNNING)
    } else {
        #[cfg(windows)]
        {
            match ultragamepad_server::sink::VigemSink::connect() {
                Ok(mut sink) => {
                    println!("Контролер: Xbox 360 (ViGEmBus) підключено");
                    run_loop(socket, &config, &mut sink, &RUNNING)
                }
                Err(err) => {
                    eprintln!("{err}");
                    process::exit(1);
                }
            }
        }
        #[cfg(not(windows))]
        {
            eprintln!(
                "Емуляція ViGEmBus підтримується лише на Windows.\n\
                 На цій ОС запускайте сервер з прапором --dry-run для тестування мережі."
            );
            process::exit(1);
        }
    };

    if let Err(err) = result {
        eprintln!("Помилка UDP-циклу: {err}");
        process::exit(1);
    }
    println!("Сервер зупинено.");
}
