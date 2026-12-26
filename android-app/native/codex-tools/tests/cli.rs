use std::fs;
use std::io::Write;
use std::path::Path;
use std::process::Command;
use std::process::Output;
use std::process::Stdio;

fn patch(root: &Path, patch: &str) -> Output {
    let mut child = Command::new(env!("CARGO_BIN_EXE_codex-tools"))
        .arg("apply_patch")
        .current_dir(root)
        .env("CODEX_TOOLS_ROOT", root)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(patch.as_bytes())
        .unwrap();
    child.wait_with_output().unwrap()
}

#[test]
fn adds_updates_moves_and_deletes() {
    let dir = tempfile::tempdir().unwrap();
    let root = dir.path();
    fs::write(root.join("a.txt"), "one\ntwo\nthree\n").unwrap();
    fs::write(root.join("old.txt"), "x\n").unwrap();
    let out = patch(
        root,
        "*** Begin Patch\n*** Add File: sub/new.txt\n+hello\n*** Update File: a.txt\n*** Move to: b.txt\n@@\n one\n-two\n+TWO\n three\n*** Delete File: old.txt\n*** End Patch\n",
    );
    assert!(out.status.success(), "{out:?}");
    assert_eq!(fs::read_to_string(root.join("sub/new.txt")).unwrap(), "hello\n");
    assert_eq!(fs::read_to_string(root.join("b.txt")).unwrap(), "one\nTWO\nthree\n");
    assert!(!root.join("a.txt").exists() && !root.join("old.txt").exists());
}

#[test]
fn cannot_leave_the_workspace() {
    let dir = tempfile::tempdir().unwrap();
    let root = dir.path().join("ws");
    let outside = dir.path().join("outside");
    fs::create_dir_all(&root).unwrap();
    fs::create_dir_all(&outside).unwrap();
    fs::write(outside.join("secret"), "keep\n").unwrap();
    std::os::unix::fs::symlink(&outside, root.join("link")).unwrap();
    std::os::unix::fs::symlink(dir.path().join("dangling"), root.join("dang")).unwrap();
    for target in [
        "../outside/evil".to_string(),
        "link/evil".to_string(),
        "dang".to_string(),
        outside.join("evil").display().to_string(),
    ] {
        let out = patch(
            &root,
            &format!("*** Begin Patch\n*** Add File: {target}\n+x\n*** End Patch\n"),
        );
        assert!(!out.status.success(), "{target} was allowed");
    }
    let out = patch(
        &root,
        "*** Begin Patch\n*** Delete File: link/secret\n*** End Patch\n",
    );
    assert!(!out.status.success());
    assert_eq!(fs::read_dir(&outside).unwrap().count(), 1);
    assert!(!dir.path().join("dangling").exists());
}

#[test]
fn searches_files() {
    let dir = tempfile::tempdir().unwrap();
    fs::write(dir.path().join("MainActivity.kt"), "").unwrap();
    fs::write(dir.path().join("other.md"), "").unwrap();
    let out = Command::new(env!("CARGO_BIN_EXE_codex-tools"))
        .args(["search", "-C"])
        .arg(dir.path())
        .arg("mainact")
        .output()
        .unwrap();
    assert_eq!(String::from_utf8_lossy(&out.stdout).trim(), "MainActivity.kt");
}
