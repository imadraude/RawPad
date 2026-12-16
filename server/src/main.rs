use std::net::{IpAddr, UdpSocket};
use std::process;
use std::sync::atomic::AtomicBool;
#[cfg(windows)]
use std::sync::atomic::Ordering;

use rawpad_server::net::{run_loop, ServerConfig};
use rawpad_server::protocol::DEFAULT_PORT;
use rawpad_server::session::WATCHDOG_TIMEOUT;
use rawpad_server::sink::DryRunSink;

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
                    .ok_or_else(|| "Flag --port requires a port number (1..65535)".to_string())?;
                port = raw
                    .parse::<u16>()
                    .map_err(|_| format!("Invalid port '{raw}'"))?;
                if port == 0 {
                    return Err("Port must be in range 1..65535".to_string());
                }
            }
            "--name" => {
                let raw = iter
                    .next()
                    .ok_or_else(|| "Flag --name requires a server name".to_string())?;
                name = raw;
            }
            other => return Err(format!("Unknown argument: {other}")),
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
        "rawpad-server v{}\n\
         Ultra-lightweight UDP virtual Xbox 360 gamepad server (ViGEmBus).\n\n\
         Usage:\n\
           rawpad-server [OPTIONS]\n\n\
         Options:\n\
           --port <1..65535>  UDP port (default {})\n\
           --name <NAME>      PC name advertised in LAN discovery\n\
           --dry-run          Run without ViGEmBus driver (logs state to stdout)\n\
           -h, --help         Show this help",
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
            eprintln!("Argument error: {err}");
            eprintln!("Run with --help for usage.");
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
            eprintln!("Failed to bind UDP {bind_addr}: {err}");
            eprintln!("Port may already be in use. Try another with --port <number>.");
            process::exit(1);
        }
    };

    let local_ip = detect_local_ip()
        .map(|ip| ip.to_string())
        .unwrap_or_else(|| "0.0.0.0".to_string());

    println!("=== RawPad Server ===");
    println!("PC:       {}", cli.name);
    println!("Address:  {}:{} (UDP)", local_ip, cli.port);
    println!("Exit:     Ctrl+C");

    let config = ServerConfig {
        port: cli.port,
        name: cli.name,
        watchdog_timeout: WATCHDOG_TIMEOUT,
    };

    let result = if cli.dry_run {
        println!("Mode:     dry-run (no virtual controller)");
        let mut sink = DryRunSink::new();
        run_loop(socket, &config, &mut sink, &RUNNING)
    } else {
        #[cfg(windows)]
        {
            match rawpad_server::sink::VigemSink::connect() {
                Ok(mut sink) => {
                    println!("Gamepad:  Xbox 360 (ViGEmBus) connected");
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
                "ViGEmBus emulation is only supported on Windows.\n\
                 On this OS, pass --dry-run to test networking without a driver."
            );
            process::exit(1);
        }
    };

    if let Err(err) = result {
        eprintln!("UDP loop error: {err}");
        process::exit(1);
    }
    println!("Server stopped.");
}
