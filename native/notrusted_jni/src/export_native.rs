use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use std::fmt::Write as _;

pub fn serialize_json_string(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('"');
    for ch in value.chars() {
        match ch {
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\u{2028}' => out.push_str("\\u2028"),
            '\u{2029}' => out.push_str("\\u2029"),
            c if (c as u32) < 32 => {
                let _ = write!(out, "\\u{:04X}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_exteragram_messenger_export_output_json_JsonContext_nativeSerializeString<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    value: JString<'local>,
) -> jstring {
    let rust_str = if value.is_null() {
        String::new()
    } else {
        match env.get_string(&value) {
            Ok(s) => s.to_string_lossy().into_owned(),
            Err(_) => String::new(),
        }
    };
    let serialized = serialize_json_string(&rust_str);
    match env.new_string(&serialized) {
        Ok(js) => js.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
