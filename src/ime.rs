use jni::objects::{JClass, JObject};
use jni::JNIEnv;
use once_cell::sync::Lazy;
use std::sync::Mutex;

use crate::voice_session::{self, VoiceSessionState};

static IME_STATE: Lazy<Mutex<Option<VoiceSessionState>>> = Lazy::new(|| Mutex::new(None));

#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_initNative(
    env: JNIEnv,
    _class: JClass,
    service: JObject,
) {
    let state = voice_session::init_session(env, service);
    *IME_STATE.lock().unwrap() = Some(state);
}

/// Only clears the session if it belongs to `service` (see recognize.rs).
#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_cleanupNative(
    env: JNIEnv,
    _class: JClass,
    service: JObject,
) {
    let mut guard = IME_STATE.lock().unwrap();
    let owned = guard
        .as_ref()
        .is_some_and(|s| env.is_same_object(&s.target_ref, &service).unwrap_or(false));
    if owned {
        if let Some(state) = guard.as_mut() {
            voice_session::cleanup_session(env, state);
        }
        *guard = None;
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_startRecording(
    env: JNIEnv,
    _class: JClass,
    session_id: jni::sys::jlong,
) -> jni::sys::jboolean {
    let mut guard = IME_STATE.lock().unwrap();
    if let Some(state) = guard.as_mut() {
        return voice_session::start_recording(env, state, session_id, false) as jni::sys::jboolean;
    }
    0
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_stopRecording(
    env: JNIEnv,
    _class: JClass,
    session_id: jni::sys::jlong,
) -> jni::sys::jboolean {
    let mut guard = IME_STATE.lock().unwrap();
    if let Some(state) = guard.as_mut() {
        return voice_session::stop_recording(env, state, session_id) as jni::sys::jboolean;
    }
    0
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_cancelRecording(
    env: JNIEnv,
    _class: JClass,
    session_id: jni::sys::jlong,
) -> jni::sys::jboolean {
    let mut guard = IME_STATE.lock().unwrap();
    if let Some(state) = guard.as_mut() {
        return voice_session::cancel_recording(env, state, session_id) as jni::sys::jboolean;
    }
    0
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_notune_transcribe_RustInputMethodService_retryRecording(
    env: JNIEnv,
    _class: JClass,
    session_id: jni::sys::jlong,
) -> jni::sys::jboolean {
    let mut guard = IME_STATE.lock().unwrap();
    if let Some(state) = guard.as_mut() {
        return voice_session::retry_recording(env, state, session_id) as jni::sys::jboolean;
    }
    0
}
