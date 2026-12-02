use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int, c_void};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Instant;

static STOP_REQUESTED: AtomicBool = AtomicBool::new(false);
static ENGINE_LOCK: Mutex<()> = Mutex::new(());

extern "C" {
    fn cogopro_cpp_init(
        model_path: *const c_char,
        mmproj_path: *const c_char,
        n_threads: c_int,
        n_ctx: c_int,
    ) -> c_int;

    fn cogopro_cpp_generate(
        prompt: *const c_char,
        image_path: *const c_char,
        on_token: extern "C" fn(*const c_char, c_int, *mut c_void) -> c_int,
        user_data: *mut c_void,
    ) -> c_int;

    fn cogopro_cpp_release();

    fn cogopro_cpp_backend_info() -> *const c_char;

    fn cogopro_cpp_last_stop_reason() -> *const c_char;
}

struct StreamContext {
    vm: JavaVM,
    callback: GlobalRef,
    utf8_buf: Vec<u8>,
    start_time: Instant,
    first_token_instant: Option<Instant>,
    first_token_ms: Option<u64>,
    token_count: u64,
}

extern "C" fn cpp_token_trampoline(
    bytes: *const c_char,
    len: c_int,
    user_data: *mut c_void,
) -> c_int {
    if STOP_REQUESTED.load(Ordering::Acquire) {
        return 1; // Signal C++ loop to abort immediately
    }
    if bytes.is_null() || len <= 0 || user_data.is_null() {
        return 0;
    }

    let ctx = unsafe { &mut *(user_data as *mut StreamContext) };
    let slice = unsafe { std::slice::from_raw_parts(bytes as *const u8, len as usize) };

    ctx.token_count += 1;
    if ctx.first_token_ms.is_none() {
        let now = Instant::now();
        ctx.first_token_instant = Some(now);
        ctx.first_token_ms = Some(now.duration_since(ctx.start_time).as_millis() as u64);
    }

    ctx.utf8_buf.extend_from_slice(slice);

    // Emit only complete UTF-8 sequences so emojis/multibyte tokens never corrupt in UI
    let valid_up_to = match std::str::from_utf8(&ctx.utf8_buf) {
        Ok(s) => s.len(),
        Err(e) => e.valid_up_to(),
    };

    if valid_up_to > 0 {
        let piece = unsafe { std::str::from_utf8_unchecked(&ctx.utf8_buf[..valid_up_to]) }.to_owned();
        ctx.utf8_buf.drain(..valid_up_to);

        if let Ok(mut env) = ctx.vm.attach_current_thread_as_daemon() {
            if let Ok(j_piece) = env.new_string(&piece) {
                let _ = env.call_method(
                    &ctx.callback,
                    "onToken",
                    "(Ljava/lang/String;)V",
                    &[JValue::Object(&j_piece)],
                );
            }

            let tps = if ctx.token_count > 1 {
                if let Some(first_inst) = ctx.first_token_instant {
                    let decode_s = first_inst.elapsed().as_secs_f64().max(0.001);
                    ((ctx.token_count - 1) as f64) / decode_s
                } else {
                    0.0
                }
            } else {
                let total_s = ctx.start_time.elapsed().as_secs_f64().max(0.001);
                1.0 / total_s
            };
            let ttft = ctx.first_token_ms.unwrap_or(0) as jint;
            let _ = env.call_method(
                &ctx.callback,
                "onMetrics",
                "(IDF)V",
                &[
                    JValue::Int(ttft),
                    JValue::Double(tps),
                    JValue::Float(ctx.token_count as f32),
                ],
            );
        }
    }

    if STOP_REQUESTED.load(Ordering::Acquire) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_cogopro_v2_engine_NativeBonsaiEngine_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    model_path: JString,
    mmproj_path: JString,
    threads: jint,
    context_size: jint,
) -> jboolean {
    let _guard = match ENGINE_LOCK.lock() {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };

    let model_str: String = match env.get_string(&model_path) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    let c_model = match CString::new(model_str) {
        Ok(c) => c,
        Err(_) => return JNI_FALSE,
    };

    let c_mmproj = if !mmproj_path.is_null() {
        env.get_string(&mmproj_path)
            .ok()
            .and_then(|s| CString::new(String::from(s)).ok())
    } else {
        None
    };

    let mmproj_ptr = c_mmproj
        .as_ref()
        .map_or(std::ptr::null(), |c| c.as_ptr());

    let rc = unsafe { cogopro_cpp_init(c_model.as_ptr(), mmproj_ptr, threads, context_size) };
    if rc == 0 {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_cogopro_v2_engine_NativeBonsaiEngine_nativeGenerateStream(
    mut env: JNIEnv,
    _class: JClass,
    prompt: JString,
    image_path: JString,
    callback: JObject,
) -> jint {
    let _guard = match ENGINE_LOCK.lock() {
        Ok(g) => g,
        Err(_) => return -1,
    };

    STOP_REQUESTED.store(false, Ordering::Release);

    let prompt_str: String = match env.get_string(&prompt) {
        Ok(s) => s.into(),
        Err(_) => return -2,
    };
    let c_prompt = match CString::new(prompt_str) {
        Ok(c) => c,
        Err(_) => return -2,
    };

    let c_image = if !image_path.is_null() {
        env.get_string(&image_path)
            .ok()
            .and_then(|s| {
                let st = String::from(s);
                if st.is_empty() { None } else { CString::new(st).ok() }
            })
    } else {
        None
    };
    let img_ptr = c_image.as_ref().map_or(std::ptr::null(), |c| c.as_ptr());

    let vm = match env.get_java_vm() {
        Ok(v) => v,
        Err(_) => return -3,
    };
    let global_cb = match env.new_global_ref(callback) {
        Ok(g) => g,
        Err(_) => return -3,
    };

    let mut stream_ctx = StreamContext {
        vm,
        callback: global_cb,
        utf8_buf: Vec::with_capacity(64),
        start_time: Instant::now(),
        first_token_instant: None,
        first_token_ms: None,
        token_count: 0,
    };

    let rc = unsafe {
        cogopro_cpp_generate(
            c_prompt.as_ptr(),
            img_ptr,
            cpp_token_trampoline,
            (&mut stream_ctx as *mut StreamContext) as *mut c_void,
        )
    };

    let reason_str = unsafe {
        let ptr = cogopro_cpp_last_stop_reason();
        if ptr.is_null() {
            "UNKNOWN"
        } else {
            CStr::from_ptr(ptr).to_str().unwrap_or("UNKNOWN")
        }
    };

    if let Ok(mut env) = stream_ctx.vm.attach_current_thread_as_daemon() {
        if let Ok(j_reason) = env.new_string(reason_str) {
            let _ = env.call_method(
                &stream_ctx.callback,
                "onComplete",
                "(Ljava/lang/String;)V",
                &[JValue::Object(&j_reason)],
            );
        }
    }

    rc as jint
}

#[no_mangle]
pub extern "system" fn Java_com_cogopro_v2_engine_NativeBonsaiEngine_nativeStop(
    _env: JNIEnv,
    _class: JClass,
) {
    STOP_REQUESTED.store(true, Ordering::Release);
}

#[no_mangle]
pub extern "system" fn Java_com_cogopro_v2_engine_NativeBonsaiEngine_nativeRelease(
    _env: JNIEnv,
    _class: JClass,
) {
    STOP_REQUESTED.store(true, Ordering::Release);
    if let Ok(_guard) = ENGINE_LOCK.lock() {
        unsafe { cogopro_cpp_release() };
    }
}

#[no_mangle]
pub extern "system" fn Java_com_cogopro_v2_engine_NativeBonsaiEngine_nativeGetBackendInfo<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    let ptr = unsafe { cogopro_cpp_backend_info() };
    let info = if ptr.is_null() {
        "Rust + C++ (llama.cpp)"
    } else {
        unsafe { CStr::from_ptr(ptr) }.to_str().unwrap_or("Rust + C++")
    };
    env.new_string(info).unwrap_or_else(|_| JString::default())
}
