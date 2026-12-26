//! Local-filesystem stand-in for `codex-exec-server`, for phone-side tools.
//!
//! When `CODEX_TOOLS_ROOT` is set, every path is resolved through symlinks and
//! rejected unless it stays inside that directory, so a model-written patch can
//! never touch anything outside the selected workspace.
//!
//! The types and the trait mirror the subset of `codex-rs/file-system` that
//! `codex-rs/apply-patch` uses.

use codex_utils_path_uri::PathUri;
use std::fs;
use std::future::Future;
use std::io;
use std::path::Path;
use std::path::PathBuf;
use std::pin::Pin;
use std::sync::Arc;
use std::sync::LazyLock;
use std::time::SystemTime;
use std::time::UNIX_EPOCH;

macro_rules! symlink_options {
    ($($name:ident),*) => {$(
        #[derive(Clone, Copy, Debug, Eq, PartialEq)]
        pub struct $name {
            pub follow_symlinks: bool,
        }
        impl Default for $name {
            fn default() -> Self {
                Self { follow_symlinks: true }
            }
        }
    )*};
}
symlink_options!(ReadFileOptions, WriteFileOptions, GetMetadataOptions);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CreateDirectoryOptions {
    pub recursive: bool,
    pub follow_symlinks: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RemoveOptions {
    pub recursive: bool,
    pub force: bool,
    pub follow_symlinks: bool,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FileMetadata {
    pub is_directory: bool,
    pub is_file: bool,
    pub is_symlink: bool,
    pub size: u64,
    pub created_at_ms: i64,
    pub modified_at_ms: i64,
}

/// Placeholder: confinement is done by [`ROOT_ENV`], not by a Codex sandbox.
#[derive(Clone, Debug)]
pub struct FileSystemSandboxContext;

pub type FileSystemResult<T> = io::Result<T>;
pub type ExecutorFileSystemFuture<'a, T> =
    Pin<Box<dyn Future<Output = FileSystemResult<T>> + Send + 'a>>;

pub trait ExecutorFileSystem: Send + Sync {
    fn canonicalize<'a>(
        &'a self,
        path: &'a PathUri,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, PathUri>;

    fn read_file<'a>(
        &'a self,
        path: &'a PathUri,
        options: ReadFileOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, Vec<u8>>;

    fn write_file<'a>(
        &'a self,
        path: &'a PathUri,
        contents: Vec<u8>,
        options: WriteFileOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()>;

    fn create_directory<'a>(
        &'a self,
        path: &'a PathUri,
        options: CreateDirectoryOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()>;

    fn get_metadata<'a>(
        &'a self,
        path: &'a PathUri,
        options: GetMetadataOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, FileMetadata>;

    fn remove<'a>(
        &'a self,
        path: &'a PathUri,
        options: RemoveOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()>;

    fn read_file_text<'a>(
        &'a self,
        path: &'a PathUri,
        options: ReadFileOptions,
        sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, String> {
        Box::pin(async move {
            let bytes = self.read_file(path, options, sandbox).await?;
            String::from_utf8(bytes).map_err(|err| io::Error::new(io::ErrorKind::InvalidData, err))
        })
    }
}

pub const ROOT_ENV: &str = "CODEX_TOOLS_ROOT";

pub static LOCAL_FS: LazyLock<Arc<dyn ExecutorFileSystem>> = LazyLock::new(|| {
    Arc::new(LocalFileSystem {
        root: std::env::var_os(ROOT_ENV).map(PathBuf::from),
    })
});

pub struct LocalFileSystem {
    root: Option<PathBuf>,
}

/// Canonicalizes the longest existing prefix of `path`, keeping the rest as is.
fn resolve(path: &Path) -> io::Result<PathBuf> {
    if path
        .components()
        .any(|part| matches!(part, std::path::Component::ParentDir))
    {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "'..' is not allowed in paths",
        ));
    }
    let mut existing = path;
    let mut rest = Vec::new();
    loop {
        // symlink_metadata: a dangling symlink exists and must fail to resolve
        // instead of being treated as a file that can be created.
        match fs::symlink_metadata(existing) {
            Ok(_) => break,
            Err(err) if err.kind() == io::ErrorKind::NotFound => {}
            Err(err) => return Err(err),
        }
        match (existing.parent(), existing.file_name()) {
            (Some(parent), Some(name)) => {
                rest.push(name.to_owned());
                existing = parent;
            }
            _ => return Err(io::Error::from(io::ErrorKind::NotFound)),
        }
    }
    let mut resolved = fs::canonicalize(existing)?;
    resolved.extend(rest.iter().rev());
    Ok(resolved)
}

impl LocalFileSystem {
    fn native(&self, uri: &PathUri, follow_symlinks: bool) -> io::Result<PathBuf> {
        let path = uri.to_abs_path()?.as_path().to_path_buf();
        if let Some(root) = &self.root {
            let root = fs::canonicalize(root)?;
            if !resolve(&path)?.starts_with(&root) {
                return Err(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    "path is outside the workspace",
                ));
            }
        }
        if !follow_symlinks
            && fs::symlink_metadata(&path).is_ok_and(|meta| meta.file_type().is_symlink())
        {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "refusing to follow a symlink",
            ));
        }
        Ok(path)
    }
}

fn millis(time: io::Result<SystemTime>) -> i64 {
    time.ok()
        .and_then(|time| time.duration_since(UNIX_EPOCH).ok())
        .and_then(|elapsed| i64::try_from(elapsed.as_millis()).ok())
        .unwrap_or(0)
}

impl ExecutorFileSystem for LocalFileSystem {
    fn canonicalize<'a>(
        &'a self,
        path: &'a PathUri,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, PathUri> {
        Box::pin(async move {
            let canonical = fs::canonicalize(self.native(path, true)?)?;
            PathUri::from_host_native_path(canonical)
                .map_err(|err| io::Error::new(io::ErrorKind::InvalidInput, err))
        })
    }

    fn read_file<'a>(
        &'a self,
        path: &'a PathUri,
        options: ReadFileOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, Vec<u8>> {
        Box::pin(async move { fs::read(self.native(path, options.follow_symlinks)?) })
    }

    fn write_file<'a>(
        &'a self,
        path: &'a PathUri,
        contents: Vec<u8>,
        options: WriteFileOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()> {
        Box::pin(async move { fs::write(self.native(path, options.follow_symlinks)?, contents) })
    }

    fn create_directory<'a>(
        &'a self,
        path: &'a PathUri,
        options: CreateDirectoryOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()> {
        Box::pin(async move {
            let path = self.native(path, options.follow_symlinks)?;
            if options.recursive {
                fs::create_dir_all(path)
            } else {
                fs::create_dir(path)
            }
        })
    }

    fn get_metadata<'a>(
        &'a self,
        path: &'a PathUri,
        options: GetMetadataOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, FileMetadata> {
        Box::pin(async move {
            let path = self.native(path, true)?;
            let link = fs::symlink_metadata(&path)?;
            let meta = if options.follow_symlinks {
                fs::metadata(&path)?
            } else {
                link.clone()
            };
            Ok(FileMetadata {
                is_directory: meta.is_dir(),
                is_file: meta.is_file(),
                is_symlink: link.file_type().is_symlink(),
                size: meta.len(),
                created_at_ms: millis(meta.created()),
                modified_at_ms: millis(meta.modified()),
            })
        })
    }

    fn remove<'a>(
        &'a self,
        path: &'a PathUri,
        options: RemoveOptions,
        _sandbox: Option<&'a FileSystemSandboxContext>,
    ) -> ExecutorFileSystemFuture<'a, ()> {
        Box::pin(async move {
            let path = self.native(path, true)?;
            let result = match fs::symlink_metadata(&path) {
                Ok(meta) if meta.is_dir() && options.recursive => fs::remove_dir_all(&path),
                Ok(meta) if meta.is_dir() => fs::remove_dir(&path),
                Ok(_) => fs::remove_file(&path),
                Err(err) => Err(err),
            };
            match result {
                Err(err) if err.kind() == io::ErrorKind::NotFound && options.force => Ok(()),
                other => other,
            }
        })
    }

}
