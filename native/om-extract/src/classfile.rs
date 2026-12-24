//! Java class files as text and back, for `me.zhanghai.android.files.viewer.classfile.NativeClassFile`
//! (Krakatau's syntax).

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::jbyteArray;
use jni::JNIEnv;
use krakatau2::{assemble, disassemble, AssemblerOptions, DisassemblerOptions, ParserOptions};

/// The text of a class. A class made on purpose to be read in two ways (Java 13 or older, 14 or
/// newer) is shown as the newer ones read it when the older reading does not work.
pub fn to_text(class: &[u8]) -> Result<String, String> {
    let read = |no_short_code_attr| {
        disassemble(class, ParserOptions { no_short_code_attr }, DisassemblerOptions { roundtrip: false })
    };
    read(false).or_else(|error| read(true).map_err(|_| error)).map(|c| c.data).map_err(|e| e.to_string())
}

/// The class file of a text with exactly one class, or messages that start with `file:line:column`.
pub fn from_text(file: &str, text: &str) -> Result<Vec<u8>, String> {
    let mut classes = assemble(text, AssemblerOptions {}).map_err(|error| error.format(file, text))?;
    match classes.len() {
        1 => Ok(classes.remove(0).data),
        n => Err(format!("{file}:1:1 One class expected, {n} found")),
    }
}

/// 1 and the result, or 0 and the message in UTF-8. Nothing that comes in may take the app down.
fn answer(env: &JNIEnv, work: impl FnOnce() -> Result<Vec<u8>, String>) -> jbyteArray {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(work))
        .unwrap_or_else(|_| Err("internal error in the assembler".to_owned()));
    let (ok, mut data) = match result {
        Ok(data) => (1, data),
        Err(message) => (0, message.into_bytes()),
    };
    data.insert(0, ok);
    env.byte_array_from_slice(&data).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_viewer_classfile_NativeClassFile_nativeDisassemble(
    env: JNIEnv,
    _class: JClass,
    class: JByteArray,
) -> jbyteArray {
    let Ok(class) = env.convert_byte_array(&class) else { return std::ptr::null_mut() };
    answer(&env, || to_text(&class).map(String::into_bytes))
}

#[no_mangle]
pub extern "system" fn Java_me_zhanghai_android_files_viewer_classfile_NativeClassFile_nativeAssemble(
    mut env: JNIEnv,
    _class: JClass,
    file: JString,
    text: JByteArray,
) -> jbyteArray {
    let Ok(text) = env.convert_byte_array(&text) else { return std::ptr::null_mut() };
    let file: String = env.get_string(&file).map(Into::into).unwrap_or_default();
    answer(&env, || from_text(&file, std::str::from_utf8(&text).map_err(|e| e.to_string())?))
}

#[cfg(test)]
mod tests {
    use super::*;

    const HELLO: &str = ".version 52 0
.class public Hello
.super java/lang/Object

.method public static main : ([Ljava/lang/String;)V
    .code stack 2 locals 1
        getstatic Field java/lang/System out Ljava/io/PrintStream;
        ldc \"¡Hola, señor! 你好 😀\"
        invokevirtual Method java/io/PrintStream println (Ljava/lang/String;)V
        return
    .end code
.end method
.end class
";

    #[test]
    fn text_and_back() {
        let class = from_text("Hello.j", HELLO).unwrap();
        assert_eq!(&class[..8], b"\xCA\xFE\xBA\xBE\0\0\0\x34");
        let text = to_text(&class).unwrap();
        assert!(text.contains("invokevirtual Method java/io/PrintStream println"), "{text}");
        // What it writes, it reads: the same class again.
        let again = from_text("Hello.j", &text).unwrap();
        assert_eq!(to_text(&again).unwrap(), text);
    }

    #[test]
    fn errors_say_the_line() {
        let error = from_text("Hello.j", &HELLO.replace("getstatic Field", "getstatik Field")).unwrap_err();
        assert!(error.starts_with("Hello.j:7:"), "{error}");
        assert!(from_text("a.j", "").unwrap_err().starts_with("a.j:1:1 "));
        assert!(from_text("a.j", &HELLO.repeat(2)).unwrap_err().contains("2 found"));
    }

    #[test]
    fn broken_classes_are_errors() {
        let class = from_text("Hello.j", HELLO).unwrap();
        assert!(to_text(b"").is_err());
        assert!(to_text(b"PK\x03\x04 not a class").is_err());
        // Cut short or with any byte changed: a text or an error, never a crash.
        for i in 0..class.len() {
            let _ = to_text(&class[..i]);
            let mut changed = class.clone();
            changed[i] ^= 0xFF;
            let _ = to_text(&changed);
        }
    }
}
