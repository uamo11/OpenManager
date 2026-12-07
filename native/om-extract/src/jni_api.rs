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
