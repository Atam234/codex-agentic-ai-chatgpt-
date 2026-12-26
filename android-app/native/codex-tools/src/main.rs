//! One small binary with the Codex tools used by the Android app.
//!
//!   codex-tools apply_patch < patch     Codex `apply_patch` in the current dir
//!   codex-tools search [flags] PATTERN  Codex fuzzy file search

use clap::Parser;
use codex_file_search::Cli;
use codex_file_search::FileMatch;
use codex_file_search::Reporter;

struct Lines;

impl Reporter for Lines {
    fn report_match(&self, found: &FileMatch) {
        println!("{}", found.path.display());
    }
    fn warn_matches_truncated(&self, total: usize, shown: usize) {
        eprintln!("showing {shown} of {total} matches");
    }
    fn warn_no_search_pattern(&self, _dir: &std::path::Path) {
        eprintln!("no search pattern given");
    }
}

fn main() -> anyhow::Result<()> {
    let mut args: Vec<String> = std::env::args().collect();
    match args.get(1).map(String::as_str) {
        Some("apply_patch") => std::process::exit(apply_patch()),
        Some("search") => {
            args.remove(1);
            let runtime = tokio::runtime::Runtime::new()?;
            runtime.block_on(codex_file_search::run_main(Cli::parse_from(args), Lines))
        }
        _ => {
            eprintln!("usage: codex-tools apply_patch|search ...");
            std::process::exit(2)
        }
    }
}

fn apply_patch() -> i32 {
    use std::io::Read;
    let mut patch = String::new();
    if let Err(err) = std::io::stdin().read_to_string(&mut patch) {
        eprintln!("cannot read patch: {err}");
        return 1;
    }
    let run = || -> anyhow::Result<bool> {
        let cwd = codex_utils_absolute_path::AbsolutePathBuf::current_dir()?;
        let cwd = codex_utils_path_uri::PathUri::from_abs_path(&cwd);
        let runtime = tokio::runtime::Builder::new_current_thread().build()?;
        Ok(runtime
            .block_on(codex_apply_patch::apply_patch(
                &patch,
                &cwd,
                &mut std::io::stdout(),
                &mut std::io::stderr(),
                codex_exec_server::LOCAL_FS.as_ref(),
                None,
            ))
            .is_ok())
    };
    match run() {
        Ok(true) => 0,
        Ok(false) => 1,
        Err(err) => {
            eprintln!("{err}");
            1
        }
    }
}
