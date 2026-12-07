//! JNI entry points for me.zhanghai.android.files.filejob.NativeExtractor.

use crate::{detect, extract, ExtractError, Options, Progress, Report};
use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jint, jlong, jlongArray};
use jni::JNIEnv;
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;

pub const FLAG_KEEP_PERMS: i32 = 1;
pub const FLAG_NO_TIMES: i32 = 2;
pub const FLAG_NO_SPACE_CHECK: i32 = 4;

/// [code, format, files, dirs, symlinks, bytes, unsafe, conflicts, need, free]
pub fn result_row(result: &Result<Report, ExtractError>, format: i32) -> [i64; 10] {
    match result {
        Ok(r) => [
            0,
            format as i64,
            r.files as i64,
            r.dirs as i64,
            r.symlinks as i64,
            r.bytes as i64,
            r.unsafe_skipped as i64,
            r.conflicts as i64,
            0,
            0,
        ],
        Err(e) => {
            let (need, free) = match e {
                ExtractError::NoSpace { need, free } => (*need as i64, *free as i64),
                _ => (0, 0),
            };
            [e.code() as i64, format as i64, 0, 0, 0, 0, 0, 0, need, free]
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeDetect(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jint {
    let path: String = match env.get_string(&path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    match std::panic::catch_unwind(|| detect(std::path::Path::new(&path))) {
        Ok(Ok(Some(f))) => f.code(),
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeExtract(
    mut env: JNIEnv,
    _class: JClass,
    src: JString,
    dest: JString,
    password: JString,
    threads: jint,
    flags: jint,
    listener: JObject,
) -> jlongArray {
    let src: String = env.get_string(&src).map(Into::into).unwrap_or_default();
    let dest: String = env.get_string(&dest).map(Into::into).unwrap_or_default();
    let password: Option<String> = if password.is_null() {
        None
    } else {
        env.get_string(&password).ok().map(Into::into)
    };
    let opts = Options {
        threads: threads.max(0) as usize,
        password,
        keep_perms: flags & FLAG_KEEP_PERMS != 0,
        keep_times: flags & FLAG_NO_TIMES == 0,
        check_space: flags & FLAG_NO_SPACE_CHECK == 0,
    };
    let src = PathBuf::from(src);
    let dest = PathBuf::from(dest);
    let format = crate::detect(&src).ok().flatten().map(|f| f.code()).unwrap_or(0);
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_tick = |p: &Progress| -> bool {
            let [files, total_files, bytes, total_bytes] = p.snapshot();
            let r = env_ref.call_method(
                listener_ref,
                "onProgress",
                "(JJJJ)Z",
                &[
                    JValue::Long(files as jlong),
                    JValue::Long(total_files as jlong),
                    JValue::Long(bytes as jlong),
                    JValue::Long(total_bytes as jlong),
                ],
            );
            match r.and_then(|v| v.z()) {
                Ok(keep_going) => keep_going,
                Err(_) => {
                    let _ = env_ref.exception_clear();
                    false
                }
            }
        };
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            extract(&src, &dest, &opts, &progress, &cancel, &mut on_tick)
        })) {
            Ok(r) => r,
            Err(_) => Err(ExtractError::Internal("panic".into())),
        }
    };
    if let Err(e) = &result {
        if let Ok(msg) = env.new_string(e.message()) {
            let _ = env.call_method(&listener, "onError", "(Ljava/lang/String;)V", &[JValue::Object(&msg)]);
            let _ = env.exception_clear();
        }
    }
    let row = result_row(&result, format);
    match env.new_long_array(row.len() as i32) {
        Ok(arr) => {
            let _ = env.set_long_array_region(&arr, 0, &row);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// [code, files, dirs, symlinks, bytesIn, bytesOut, parts]
#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeZip(
    mut env: JNIEnv,
    _class: JClass,
    sources: jni::objects::JObjectArray,
    dest: JString,
    threads: jint,
    level: jint,
    listener: JObject,
) -> jlongArray {
    use crate::compress::{compress_zip, CompressOptions};
    let mut paths = Vec::new();
    let count = env.get_array_length(&sources).unwrap_or(0);
    for i in 0..count {
        if let Ok(obj) = env.get_object_array_element(&sources, i) {
            let s: JString = obj.into();
            let path: Option<String> = env.get_string(&s).ok().map(Into::into);
            if let Some(p) = path {
                paths.push(PathBuf::from(p));
            }
            let _ = env.delete_local_ref(s);
        }
    }
    let dest: String = env.get_string(&dest).map(Into::into).unwrap_or_default();
    let dest = PathBuf::from(dest);
    let opts = CompressOptions { threads: threads.max(0) as usize, level };
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_tick = |p: &Progress| -> bool {
            let [files, total_files, bytes, total_bytes] = p.snapshot();
            let r = env_ref.call_method(
                listener_ref,
                "onProgress",
                "(JJJJ)Z",
                &[
                    JValue::Long(files as jlong),
                    JValue::Long(total_files as jlong),
                    JValue::Long(bytes as jlong),
                    JValue::Long(total_bytes as jlong),
                ],
            );
            match r.and_then(|v| v.z()) {
                Ok(keep_going) => keep_going,
                Err(_) => {
                    let _ = env_ref.exception_clear();
                    false
                }
            }
        };
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            compress_zip(&paths, &dest, &opts, &progress, &cancel, &mut on_tick)
        })) {
            Ok(r) => r,
            Err(_) => Err(ExtractError::Internal("panic".into())),
        }
    };
    let row: [i64; 7] = match &result {
        Ok(r) => [0, r.files as i64, r.dirs as i64, r.symlinks as i64, r.bytes_in as i64, r.bytes_out as i64, r.parts as i64],
        Err(e) => {
            if let Ok(msg) = env.new_string(e.message()) {
                let _ = env.call_method(&listener, "onError", "(Ljava/lang/String;)V", &[JValue::Object(&msg)]);
                let _ = env.exception_clear();
            }
            [e.code() as i64, 0, 0, 0, 0, 0, 0]
        }
    };
    match env.new_long_array(row.len() as i32) {
        Ok(arr) => {
            let _ = env.set_long_array_region(&arr, 0, &row);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// MDict dictionary (.mdx from one MdxBuilder text file, .mdd from files and folders) at
/// `dest`: [code, entries, bytesIn, bytesOut]. Progress arrives as onProgress(0, 0, done, total).
#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeMdictPack(
    mut env: JNIEnv,
    _class: JClass,
    sources: jni::objects::JObjectArray,
    dest: JString,
    listener: JObject,
) -> jlongArray {
    let mut paths = Vec::new();
    let count = env.get_array_length(&sources).unwrap_or(0);
    for i in 0..count {
        if let Ok(obj) = env.get_object_array_element(&sources, i) {
            let s: JString = obj.into();
            let path: Option<String> = env.get_string(&s).ok().map(Into::into);
            if let Some(p) = path {
                paths.push(PathBuf::from(p));
            }
            let _ = env.delete_local_ref(s);
        }
    }
    let dest: String = env.get_string(&dest).map(Into::into).unwrap_or_default();
    let dest = PathBuf::from(dest);
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_tick = |done: u64, total: u64| -> bool {
            let r = env_ref.call_method(
                listener_ref,
                "onProgress",
                "(JJJJ)Z",
                &[JValue::Long(0), JValue::Long(0), JValue::Long(done as jlong), JValue::Long(total as jlong)],
            );
            match r.and_then(|v| v.z()) {
                Ok(keep_going) => keep_going,
                Err(_) => {
                    let _ = env_ref.exception_clear();
                    false
                }
            }
        };
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            crate::mdict::pack(&paths, &dest, &cancel, &mut on_tick)
        })) {
            Ok(r) => r,
            Err(_) => Err(ExtractError::Internal("panic".into())),
        }
    };
    let row: [i64; 4] = match &result {
        Ok(r) => [0, r.entries as i64, r.bytes_in as i64, r.bytes_out as i64],
        Err(e) => {
            if let Ok(msg) = env.new_string(e.message()) {
                let _ = env.call_method(&listener, "onError", "(Ljava/lang/String;)V", &[JValue::Object(&msg)]);
                let _ = env.exception_clear();
            }
            [e.code() as i64, 0, 0, 0]
        }
    };
    match env.new_long_array(row.len() as i32) {
        Ok(arr) => {
            let _ = env.set_long_array_region(&arr, 0, &row);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

fn jstring_to_path(env: &mut JNIEnv, s: &JString) -> PathBuf {
    let v: String = env.get_string(s).map(Into::into).unwrap_or_default();
    PathBuf::from(v)
}

fn long_row(env: &mut JNIEnv, row: &[i64]) -> jlongArray {
    match env.new_long_array(row.len() as i32) {
        Ok(arr) => {
            let _ = env.set_long_array_region(&arr, 0, row);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

fn progress_call(env: &mut JNIEnv, listener: &JObject, a: u64, b: u64, c: u64, d: u64) -> bool {
    let r = env.call_method(
        listener,
        "onProgress",
        "(JJJJ)Z",
        &[JValue::Long(a as jlong), JValue::Long(b as jlong), JValue::Long(c as jlong), JValue::Long(d as jlong)],
    );
    match r.and_then(|v| v.z()) {
        Ok(k) => k,
        Err(_) => {
            let _ = env.exception_clear();
            false
        }
    }
}

/// Name search under `root` (case-insensitive, symlinks not followed): batches of absolute
/// paths go to listener.onBatch(String[]): Boolean every `interval_ms`. [code, matches]; code 7
/// when the root cannot be read (the caller then walks it the old way).
#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeSearch(
    mut env: JNIEnv,
    _class: JClass,
    root: JString,
    query: JString,
    interval_ms: jlong,
    listener: JObject,
) -> jlongArray {
    let root = jstring_to_path(&mut env, &root);
    let query: String = env.get_string(&query).map(Into::into).unwrap_or_default();
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_batch = |batch: Vec<PathBuf>| -> bool {
            let Ok(arr) = env_ref.new_object_array(batch.len() as i32, "java/lang/String", JObject::null()) else {
                return false;
            };
            for (i, p) in batch.iter().enumerate() {
                if let Ok(s) = env_ref.new_string(p.to_string_lossy()) {
                    let _ = env_ref.set_object_array_element(&arr, i as i32, &s);
                    let _ = env_ref.delete_local_ref(s);
                }
            }
            let r = env_ref.call_method(listener_ref, "onBatch", "([Ljava/lang/String;)Z", &[JValue::Object(&arr)]);
            let _ = env_ref.delete_local_ref(arr);
            match r.and_then(|v| v.z()) {
                Ok(k) => k,
                Err(_) => {
                    let _ = env_ref.exception_clear();
                    false
                }
            }
        };
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            crate::walk::search(&root, &query, &cancel, std::time::Duration::from_millis(interval_ms.max(20) as u64), &mut on_batch)
        }))
    };
    let row = match result {
        Ok(Ok(n)) if !cancel.load(std::sync::atomic::Ordering::Relaxed) => [0, n as i64],
        Ok(Ok(_)) => [2, 0],
        Ok(Err(_)) => [7, 0],
        Err(_) => [9, 0],
    };
    long_row(&mut env, &row)
}

/// [code, files, dirs, bytes, unreadable] under `root`; progress as onProgress(files, dirs,
/// bytes, 0).
#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeDirSize(
    mut env: JNIEnv,
    _class: JClass,
    root: JString,
    listener: JObject,
) -> jlongArray {
    let root = jstring_to_path(&mut env, &root);
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_tick = |s: &crate::walk::DirSize| progress_call(env_ref, listener_ref, s.files, s.dirs, s.bytes, 0);
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            crate::walk::dir_size(&root, &cancel, std::time::Duration::from_millis(crate::TICK_MS * 2), &mut on_tick)
        }))
    };
    let row = match result {
        Ok(Ok(s)) => [0, s.files as i64, s.dirs as i64, s.bytes as i64, s.unreadable as i64],
        Ok(Err(e)) if e.kind() == std::io::ErrorKind::Interrupted => [2, 0, 0, 0, 0],
        Ok(Err(_)) => [7, 0, 0, 0, 0],
        Err(_) => [9, 0, 0, 0, 0],
    };
    long_row(&mut env, &row)
}

/// Duplicate groups under `root`, as lines: "G\t<size>" starts a group, "<mtimeMs>\t<path>" is
/// one of its files. Null when the root cannot be read or on cancel. Progress:
/// onProgress(phase, scanned, done, total).
#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_filejob_NativeExtractor_nativeDuplicates(
    mut env: JNIEnv,
    _class: JClass,
    root: JString,
    recursive: jni::sys::jboolean,
    min_size: jlong,
    extensions: JString,
    listener: JObject,
) -> jni::sys::jobjectArray {
    let root = jstring_to_path(&mut env, &root);
    let exts: String = env.get_string(&extensions).map(Into::into).unwrap_or_default();
    let extensions: Vec<String> = exts
        .split([',', ';', ' '])
        .map(|e| e.trim().trim_start_matches('.').to_lowercase())
        .filter(|e| !e.is_empty() && e != "*")
        .collect();
    let opts = crate::dups::DupOptions { recursive: recursive != 0, min_size: min_size.max(0) as u64, extensions, threads: 0 };
    let cancel = AtomicBool::new(false);
    let result = {
        let env_ref = &mut env;
        let listener_ref = &listener;
        let mut on_tick = |p: crate::dups::DupProgress| progress_call(env_ref, listener_ref, p[0], p[1], p[2], p[3]);
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| crate::dups::find(&root, &opts, &cancel, &mut on_tick)))
    };
    let report = match result {
        Ok(Ok(r)) => r,
        _ => return std::ptr::null_mut(),
    };
    let mut lines = vec![format!("S\t{}", report.scanned)];
    for g in &report.groups {
        lines.push(format!("G\t{}", g.size));
        for f in &g.files {
            lines.push(format!("{}\t{}", f.mtime_ms, f.path.to_string_lossy()));
        }
    }
    let Ok(arr) = env.new_object_array(lines.len() as i32, "java/lang/String", JObject::null()) else {
        return std::ptr::null_mut();
    };
    for (i, l) in lines.iter().enumerate() {
        if let Ok(s) = env.new_string(l) {
            let _ = env.set_object_array_element(&arr, i as i32, &s);
            let _ = env.delete_local_ref(s);
        }
    }
    arr.into_raw()
}
