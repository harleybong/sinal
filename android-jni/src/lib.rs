//! Ponte JNI do Sinal.
//!
//! Interface Android em Kotlin e núcleo em Rust via NDK, mesmo
//! padrão dos outros apps. A fronteira aqui é direta, sem JSON,
//! porque o medidor lê blocos de PCM muitas vezes por segundo.
//!
//! Lado Kotlin, em app.sinal.RustCore:
//! ```kotlin
//! object RustCore {
//!     init { System.loadLibrary("sinal") }
//!     @JvmStatic external fun nativeVersion(): String?
//!     @JvmStatic external fun nativeWavHeader(
//!         channels: Int, sampleRate: Int, dataBytes: Long,
//!     ): ByteArray?
//!     @JvmStatic external fun nativeAnalyze(
//!         pcm: ByteArray, length: Int,
//!     ): DoubleArray?
//!     @JvmStatic external fun nativeCompensation(
//!         delayMs: Long, sampleRate: Int,
//!     ): LongArray?
//!     @JvmStatic external fun nativeApplyGain(
//!         pcm: ByteArray, length: Int, gainPermille: Int,
//!     ): ByteArray?
//!     @JvmStatic external fun nativeMedianLatency(
//!         samples: DoubleArray,
//!     ): Double
//!     @JvmStatic external fun nativeCompareVersions(
//!         a: String, b: String,
//!     ): Int
//!     @JvmStatic external fun nativeValidRecordingName(
//!         name: String,
//!     ): Boolean
//!     @JvmStatic external fun nativeSessionFileName(
//!         stamp: String, collisionSuffix: Int, track: Int,
//!     ): String?
//!     @JvmStatic external fun nativeSessionKey(name: String): String?
//!     @JvmStatic external fun nativeRecordingTrack(name: String): Int
//!     @JvmStatic external fun nativeMixReturn(
//!         first: ByteArray, firstLength: Int, firstChannels: Int,
//!         second: ByteArray, secondLength: Int, secondChannels: Int,
//!         gainPermille: Int,
//!     ): ByteArray?
//! }
//! ```

use jni::objects::{JByteArray, JClass, JDoubleArray, JLongArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

fn return_string(env: &JNIEnv, value: String) -> jstring {
    match env.new_string(value) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    return_string(&env, env!("CARGO_PKG_VERSION").to_string())
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeWavHeader<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    channels: jint,
    sample_rate: jint,
    data_bytes: jlong,
) -> JByteArray<'a> {
    let header = u16::try_from(channels)
        .ok()
        .zip(u32::try_from(sample_rate).ok())
        .zip(u64::try_from(data_bytes).ok())
        .and_then(|((c, r), d)| sinal_core::wav_header(c, r, d));
    match header {
        Some(bytes) => env
            .byte_array_from_slice(&bytes)
            .unwrap_or_else(|_| JByteArray::default()),
        None => JByteArray::default(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeAnalyze<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    pcm: JByteArray<'a>,
    length: jint,
) -> JDoubleArray<'a> {
    let fallback = [sinal_core::DB_FLOOR, sinal_core::DB_FLOOR, 0.0, 0.0];
    let values = (|| -> Option<[f64; 4]> {
        let len = usize::try_from(length).ok()?;
        let mut signed = vec![0i8; len];
        env.get_byte_array_region(&pcm, 0, &mut signed).ok()?;
        let buffer: Vec<u8> = signed.iter().map(|b| *b as u8).collect();
        let level = sinal_core::analyze_pcm16(&buffer);
        Some([
            level.peak_db,
            level.rms_db,
            f64::from(level.clipping_samples),
            level.peak_linear,
        ])
    })()
    .unwrap_or(fallback);
    match env.new_double_array(4) {
        Ok(array) => {
            let _ = env.set_double_array_region(&array, 0, &values);
            array
        }
        Err(_) => JDoubleArray::default(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeCompensation<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    delay_ms: jlong,
    sample_rate: jint,
) -> JLongArray<'a> {
    let plan = u32::try_from(sample_rate)
        .map(|rate| sinal_core::compensation_plan(delay_ms, rate))
        .unwrap_or(sinal_core::Compensation {
            trim_frames: 0,
            pad_frames: 0,
        });
    let values = [plan.trim_frames as i64, plan.pad_frames as i64];
    match env.new_long_array(2) {
        Ok(array) => {
            let _ = env.set_long_array_region(&array, 0, &values);
            array
        }
        Err(_) => JLongArray::default(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeMedianLatency(
    env: JNIEnv,
    _class: JClass,
    samples: JDoubleArray,
) -> f64 {
    let len = match env.get_array_length(&samples) {
        Ok(n) if n > 0 => n as usize,
        _ => return -1.0,
    };
    let mut buffer = vec![0f64; len];
    if env
        .get_double_array_region(&samples, 0, &mut buffer)
        .is_err()
    {
        return -1.0;
    }
    sinal_core::median_latency_ms(&buffer).unwrap_or(-1.0)
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeCompareVersions(
    mut env: JNIEnv,
    _class: JClass,
    a: JString,
    b: JString,
) -> jint {
    let left: String = match env.get_string(&a) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let right: String = match env.get_string(&b) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    sinal_core::compare_versions(&left, &right)
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeValidRecordingName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jboolean {
    let value: String = match env.get_string(&name) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    if sinal_core::valid_recording_name(&value) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeApplyGain<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    pcm: JByteArray<'a>,
    length: jint,
    gain_permille: jint,
) -> JByteArray<'a> {
    let output = (|| -> Option<Vec<u8>> {
        let len = usize::try_from(length).ok()?;
        let gain = u32::try_from(gain_permille).ok()?;
        let mut signed = vec![0i8; len];
        env.get_byte_array_region(&pcm, 0, &mut signed).ok()?;
        let buffer: Vec<u8> = signed.iter().map(|b| *b as u8).collect();
        Some(sinal_core::apply_gain_pcm16(&buffer, gain))
    })();
    match output {
        Some(bytes) => env
            .byte_array_from_slice(&bytes)
            .unwrap_or_else(|_| JByteArray::default()),
        None => JByteArray::default(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeSessionFileName(
    mut env: JNIEnv,
    _class: JClass,
    stamp: JString,
    collision_suffix: jint,
    track: jint,
) -> jstring {
    let stamp: String = match env.get_string(&stamp) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let name = u32::try_from(collision_suffix)
        .ok()
        .zip(u8::try_from(track).ok())
        .and_then(|(suffix, track)| sinal_core::session_file_name(&stamp, suffix, track));
    match name {
        Some(value) => return_string(&env, value),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeSessionKey(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jstring {
    let name: String = match env.get_string(&name) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    match sinal_core::session_key(&name) {
        Some(value) => return_string(&env, value),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_sinal_RustCore_nativeRecordingTrack(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jint {
    let name: String = match env.get_string(&name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    jint::from(sinal_core::recording_track(&name))
}

fn read_pcm(env: &JNIEnv, pcm: &JByteArray, length: jint) -> Option<Vec<u8>> {
    let len = usize::try_from(length).ok()?;
    let mut signed = vec![0i8; len];
    env.get_byte_array_region(pcm, 0, &mut signed).ok()?;
    Some(signed.iter().map(|b| *b as u8).collect())
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_app_sinal_RustCore_nativeMixReturn<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    first: JByteArray<'a>,
    first_length: jint,
    first_channels: jint,
    second: JByteArray<'a>,
    second_length: jint,
    second_channels: jint,
    gain_permille: jint,
) -> JByteArray<'a> {
    let output = (|| -> Option<Vec<u8>> {
        let first_pcm = read_pcm(&env, &first, first_length)?;
        let second_pcm = read_pcm(&env, &second, second_length)?;
        Some(sinal_core::mix_return_pcm16(
            &first_pcm,
            u16::try_from(first_channels).ok()?,
            &second_pcm,
            u16::try_from(second_channels).ok()?,
            u32::try_from(gain_permille).ok()?,
        ))
    })();
    match output {
        Some(bytes) => env
            .byte_array_from_slice(&bytes)
            .unwrap_or_else(|_| JByteArray::default()),
        None => JByteArray::default(),
    }
}
