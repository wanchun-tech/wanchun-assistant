//! 相机：NDK Camera2 取帧（AImageReader）→ 灰度解码（rqrr）→ RGBA 预览。
//!
//! 只用 C API（`libcamera2ndk.so` + `libmediandk.so`），不经过 Java/WebView。
//! 取帧是阻塞的：打开相机、下发一次预览请求、等到第一帧（或超时）就收工，
//! 方便先证明链路通；连续取景在预览页里复用同一套结构。

use std::ffi::c_void;
use std::sync::{Arc, Condvar, Mutex, OnceLock};
use std::time::{Duration, Instant};

/// 最近一帧的 RGBA（宽、高、像素），给 UI 画预览用。
pub static LAST_FRAME: OnceLock<Mutex<Option<(u32, u32, Arc<[u8]>)>>> = OnceLock::new();

/// 实时取景状态：后台线程取帧写这里，UI 用 set_interval 拉取。
pub struct Preview {
    pub stop: Arc<std::sync::atomic::AtomicBool>,
    pub frames: Arc<std::sync::atomic::AtomicU64>,
    pub latest: Arc<Mutex<Option<(u32, u32, Arc<[u8]>)>>>,
    pub code: Arc<Mutex<String>>,
}

static PREVIEW: OnceLock<Mutex<Option<Preview>>> = OnceLock::new();

fn preview_slot() -> &'static Mutex<Option<Preview>> {
    PREVIEW.get_or_init(|| Mutex::new(None))
}

/// 正在推帧时返回最新一帧和累计帧数。
pub fn take_latest() -> Option<(u32, u32, Arc<[u8]>, u64, String)> {
    let guard = preview_slot().lock().ok()?;
    let preview = guard.as_ref()?;
    let frames = preview
        .frames
        .load(std::sync::atomic::Ordering::Relaxed);
    let latest = preview.latest.lock().ok()?.clone()?;
    let code = preview.code.lock().map(|slot| slot.clone()).unwrap_or_default();
    Some((latest.0, latest.1, latest.2, frames, code))
}

pub fn is_streaming() -> bool {
    preview_slot()
        .lock()
        .map(|guard| guard.is_some())
        .unwrap_or(false)
}

pub fn stop_preview() {
    if let Ok(mut guard) = preview_slot().lock() {
        if let Some(preview) = guard.take() {
            preview
                .stop
                .store(true, std::sync::atomic::Ordering::Release);
        }
    }
}

pub struct GrabResult {
    pub width: u32,
    pub height: u32,
    pub code: String,
    pub note: String,
}

fn frame_slot() -> &'static Mutex<Option<(u32, u32, Arc<[u8]>)>> {
    LAST_FRAME.get_or_init(|| Mutex::new(None))
}

pub fn last_frame() -> Option<(u32, u32, Arc<[u8]>)> {
    frame_slot().lock().ok().and_then(|slot| slot.clone())
}

/// 供 UI 定时器把后台线程取到的最新帧放到预览区。
pub fn set_last_frame(width: u32, height: u32, pixels: Arc<[u8]>) {
    if let Ok(mut slot) = frame_slot().lock() {
        *slot = Some((width, height, pixels));
    }
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use ndk::media::image_reader::{AcquireResult, ImageFormat, ImageReader};

    #[repr(C)]
    struct ACameraDevice {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct ACaptureRequest {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct ACameraCaptureSession {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct ACaptureSessionOutputContainer {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct ACaptureSessionOutput {
        _private: [u8; 0],
    }
    #[repr(C)]
    struct ACameraOutputTarget {
        _private: [u8; 0],
    }

    #[repr(C)]
    struct CameraIdList {
        num_cameras: i32,
        camera_ids: *mut *const std::ffi::c_char,
    }

    type DeviceCallback = unsafe extern "C" fn(*mut c_void, *mut c_void);
    #[repr(C)]
    struct DeviceCallbacks {
        context: *mut c_void,
        on_disconnected: Option<DeviceCallback>,
        on_error: Option<DeviceCallback>,
    }

    type SessionCallback = unsafe extern "C" fn(*mut c_void, *mut c_void);
    #[repr(C)]
    struct SessionCallbacks {
        context: *mut c_void,
        on_closed: Option<SessionCallback>,
        on_ready: Option<SessionCallback>,
        on_active: Option<SessionCallback>,
    }

    #[link(name = "camera2ndk")]
    unsafe extern "C" {
        fn ACameraManager_create() -> *mut c_void;
        fn ACameraManager_delete(manager: *mut c_void);
        fn ACameraManager_getCameraIdList(manager: *mut c_void, list: *mut *mut CameraIdList) -> i32;
        fn ACameraManager_deleteCameraIdList(list: *mut CameraIdList);
        fn ACameraManager_openCamera(
            manager: *mut c_void,
            camera_id: *const std::ffi::c_char,
            callbacks: *const DeviceCallbacks,
            device: *mut *mut ACameraDevice,
        ) -> i32;
        fn ACameraDevice_close(device: *mut ACameraDevice) -> i32;

        fn ACaptureSessionOutputContainer_create(container: *mut *mut ACaptureSessionOutputContainer) -> i32;
        fn ACaptureSessionOutputContainer_free(container: *mut ACaptureSessionOutputContainer);
        fn ACaptureSessionOutputContainer_add(
            container: *mut ACaptureSessionOutputContainer,
            output: *const ACaptureSessionOutput,
        ) -> i32;
        fn ACaptureSessionOutput_create(window: *mut c_void, output: *mut *mut ACaptureSessionOutput) -> i32;
        fn ACaptureSessionOutput_free(output: *mut ACaptureSessionOutput);
        fn ACameraOutputTarget_create(window: *mut c_void, target: *mut *mut ACameraOutputTarget) -> i32;
        fn ACameraOutputTarget_free(target: *mut ACameraOutputTarget);

        fn ACameraDevice_createCaptureRequest(
            device: *mut ACameraDevice,
            template: i32,
            request: *mut *mut ACaptureRequest,
        ) -> i32;
        fn ACaptureRequest_addTarget(request: *mut ACaptureRequest, target: *const ACameraOutputTarget) -> i32;
        fn ACaptureRequest_free(request: *mut ACaptureRequest);

        fn ACameraDevice_createCaptureSession(
            device: *mut ACameraDevice,
            outputs: *const ACaptureSessionOutputContainer,
            callbacks: *const SessionCallbacks,
            session: *mut *mut ACameraCaptureSession,
        ) -> i32;
        fn ACameraCaptureSession_setRepeatingRequest(
            session: *mut ACameraCaptureSession,
            callbacks: *const c_void,
            num_requests: i32,
            requests: *mut *mut ACaptureRequest,
            sequence_id: *mut i32,
        ) -> i32;
        fn ACameraCaptureSession_close(session: *mut ACameraCaptureSession) -> i32;
    }

    unsafe extern "C" fn on_disconnected(_device: *mut c_void, _context: *mut c_void) {}
    unsafe extern "C" fn on_error(_device: *mut c_void, _context: *mut c_void) {}
    unsafe extern "C" fn on_closed(_session: *mut c_void, _context: *mut c_void) {}
    unsafe extern "C" fn on_ready(_session: *mut c_void, _context: *mut c_void) {}
    unsafe extern "C" fn on_active(_session: *mut c_void, _context: *mut c_void) {}

    pub fn grab() -> Result<GrabResult, String> {
        crate::alog::info("wanchun-cam", "grab: 开始");
        let result = grab_inner();
        match &result {
            Ok(value) => crate::alog::info("wanchun-cam", &format!("grab: 完成 {}", value.note)),
            Err(error) => crate::alog::info("wanchun-cam", &format!("grab: 失败 {error}")),
        }
        result
    }

    fn grab_inner() -> Result<GrabResult, String> {
        let shared: Arc<(Mutex<Option<Vec<u8>>>, Condvar)> = Arc::new((Mutex::new(None), Condvar::new()));
        let width = 1280i32;
        let height = 720i32;

        let mut reader = ImageReader::new(width, height, ImageFormat::YUV_420_888, 2)
            .map_err(|error| format!("AImageReader 创建失败：{error}"))?;

        {
            let shared = Arc::clone(&shared);
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(mut image)) = reader.acquire_next_image() {
                        if let Ok(data) = image.plane_data(0) {
                            let mut slot = shared.0.lock().expect("frame lock");
                            if slot.is_none() {
                                *slot = Some(data.to_vec());
                                shared.1.notify_all();
                            }
                        }
                    }
                }))
                .map_err(|error| format!("set_image_listener 失败：{error}"))?;
        }

        let window = reader
            .window()
            .map_err(|error| format!("取 ANativeWindow 失败：{error}"))?;

        unsafe {
            let manager = ACameraManager_create();
            if manager.is_null() {
                return Err("ACameraManager_create 返回空".to_owned());
            }

            let mut ids: *mut CameraIdList = std::ptr::null_mut();
            if ACameraManager_getCameraIdList(manager, &mut ids) != 0 || ids.is_null() {
                ACameraManager_delete(manager);
                return Err("没有可用相机（getCameraIdList 为空）".to_owned());
            }
            let count = (*ids).num_cameras;
            if count <= 0 {
                ACameraManager_deleteCameraIdList(ids);
                ACameraManager_delete(manager);
                return Err("这台设备没有相机".to_owned());
            }
            let camera_id = *(*ids).camera_ids;

            let device_callbacks = DeviceCallbacks {
                context: std::ptr::null_mut(),
                on_disconnected: Some(on_disconnected),
                on_error: Some(on_error),
            };
            crate::alog::info("wanchun-cam", "openCamera: 调用");
            let mut device: *mut ACameraDevice = std::ptr::null_mut();
            let opened = ACameraManager_openCamera(manager, camera_id, &device_callbacks, &mut device);
            ACameraManager_deleteCameraIdList(ids);
            if opened != 0 || device.is_null() {
                ACameraManager_delete(manager);
                return Err(format!("打开相机失败（status {opened}）"));
            }

            let mut container: *mut ACaptureSessionOutputContainer = std::ptr::null_mut();
            ACaptureSessionOutputContainer_create(&mut container);
            let mut output: *mut ACaptureSessionOutput = std::ptr::null_mut();
            ACaptureSessionOutput_create(window.ptr().as_ptr().cast(), &mut output);
            ACaptureSessionOutputContainer_add(container, output);
            let mut target: *mut ACameraOutputTarget = std::ptr::null_mut();
            ACameraOutputTarget_create(window.ptr().as_ptr().cast(), &mut target);

            let session_callbacks = SessionCallbacks {
                context: std::ptr::null_mut(),
                on_closed: Some(on_closed),
                on_ready: Some(on_ready),
                on_active: Some(on_active),
            };
            let mut session: *mut ACameraCaptureSession = std::ptr::null_mut();
            let created = ACameraDevice_createCaptureSession(device, container, &session_callbacks, &mut session);

            let mut request: *mut ACaptureRequest = std::ptr::null_mut();
            // ACAMERA_TEMPLATE_PREVIEW = 1
            ACameraDevice_createCaptureRequest(device, 1, &mut request);
            ACaptureRequest_addTarget(request, target);

            crate::alog::info(
                "wanchun-cam",
                &format!("createCaptureSession status={created}, 下发预览请求"),
            );
            if created == 0 && !session.is_null() {
                let mut requests = [request];
                let mut sequence = 0i32;
                ACameraCaptureSession_setRepeatingRequest(
                    session,
                    std::ptr::null(),
                    1,
                    requests.as_mut_ptr(),
                    &mut sequence,
                );
            } else {
                // 会话没建起来时，至少让请求对象释放
                ACaptureRequest_free(request);
            }

            // 等第一帧（最多 3 秒）
            let deadline = Instant::now() + Duration::from_secs(3);
            let mut luma = None;
            while Instant::now() < deadline {
                let slot = shared.0.lock().expect("frame lock");
                if slot.is_some() {
                    luma = slot.clone();
                    break;
                }
                let (slot, timeout) = shared
                    .1
                    .wait_timeout(slot, Duration::from_millis(200))
                    .expect("frame wait");
                if slot.is_some() {
                    luma = slot.clone();
                    let _ = timeout;
                    break;
                }
            }

            if created == 0 {
                ACameraCaptureSession_close(session);
            }
            ACaptureRequest_free(request);
            ACameraOutputTarget_free(target);
            ACaptureSessionOutput_free(output);
            ACaptureSessionOutputContainer_free(container);
            ACameraDevice_close(device);
            ACameraManager_delete(manager);

            let Some(luma) = luma else {
                return Err("相机已打开，但 3 秒内没拿到帧".to_owned());
            };

            let (w, h) = (width as u32, height as u32);
            let expected = (w * h) as usize;
            if luma.len() < expected {
                return Err(format!("帧数据不完整：{} < {expected}", luma.len()));
            }

            // 灰度 → 预览 RGBA
            let mut rgba = Vec::with_capacity(expected * 4);
            for value in &luma[..expected] {
                rgba.extend_from_slice(&[*value, *value, *value, 255]);
            }
            if let Ok(mut slot) = frame_slot().lock() {
                *slot = Some((w, h, Arc::from(rgba.into_boxed_slice())));
            }

            // rqrr 解码
            let gray = image::GrayImage::from_raw(w, h, luma[..expected].to_vec())
                .ok_or_else(|| "灰度图构造失败".to_owned())?;
            let mut prepared = rqrr::PreparedImage::prepare(gray);
            let grids = prepared.detect_grids();
            let code = grids
                .iter()
                .filter_map(|grid| grid.decode().ok())
                .map(|(_, text)| text)
                .next();

            Ok(GrabResult {
                width: w,
                height: h,
                code: code.clone().unwrap_or_default(),
                note: if code.is_some() {
                    format!("相机 {w}x{h}，识别到二维码")
                } else {
                    format!("相机 {w}x{h}，帧已取到，未识别到二维码")
                },
            })
        }
    }

    pub fn start_preview() -> Result<(), String> {
        static CAMERA: Mutex<()> = Mutex::new(());
        let mut guard = super::preview_slot()
            .lock()
            .map_err(|_| "preview 锁失败".to_owned())?;
        if guard.is_some() {
            return Ok(());
        }
        let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let frames = Arc::new(std::sync::atomic::AtomicU64::new(0));
        let latest: Arc<Mutex<Option<(u32, u32, Arc<[u8]>)>>> = Arc::new(Mutex::new(None));
        let code: Arc<Mutex<String>> = Arc::new(Mutex::new(String::new()));
        *guard = Some(super::Preview {
            stop: stop.clone(),
            frames: frames.clone(),
            latest: latest.clone(),
            code: code.clone(),
        });
        std::thread::spawn(move || {
            let _camera = CAMERA.lock().expect("camera lock");
            if stop.load(std::sync::atomic::Ordering::Acquire) {
                return;
            }
            if let Err(error) = run_preview(stop.clone(), frames, latest, code) {
                crate::alog::info("wanchun-cam", &format!("预览线程结束：{error}"));
                let mut guard = super::preview_slot().lock().expect("preview lock");
                if guard.as_ref().is_some_and(|preview| Arc::ptr_eq(&preview.stop, &stop)) {
                    guard.take();
                }
            }
        });
        Ok(())
    }

    fn run_preview(
        stop: Arc<std::sync::atomic::AtomicBool>,
        frames: Arc<std::sync::atomic::AtomicU64>,
        latest: Arc<Mutex<Option<(u32, u32, Arc<[u8]>)>>>,
        code: Arc<Mutex<String>>,
    ) -> Result<(), String> {
        use std::sync::atomic::Ordering;

        let width = 640i32;
        let height = 480i32;
        let need = (width as usize) * (height as usize);

        let mut reader = ImageReader::new(width, height, ImageFormat::YUV_420_888, 3)
            .map_err(|error| format!("AImageReader 创建失败：{error}"))?;
        {
            let counter = frames.clone();
            let slot = latest.clone();
            let code_slot = code.clone();
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(mut image)) = reader.acquire_next_image() {
                        if let Ok(data) = image.plane_data(0) {
                            if data.len() >= need {
                                let mut rgba = Vec::with_capacity(need * 4);
                                for value in &data[..need] {
                                    rgba.extend_from_slice(&[*value, *value, *value, 255]);
                                }
                                if let Ok(mut guard) = slot.lock() {
                                    *guard = Some((
                                        width as u32,
                                        height as u32,
                                        Arc::from(rgba.into_boxed_slice()),
                                    ));
                                }
                                let frame_number = counter.fetch_add(1, Ordering::Relaxed);
                                // 每 3 帧解一次码，避免占满解码线程
                                if frame_number % 3 == 0 {
                                    if let Some(gray) = image::GrayImage::from_raw(
                                        width as u32,
                                        height as u32,
                                        data[..need].to_vec(),
                                    ) {
                                        let mut prepared = rqrr::PreparedImage::prepare(gray);
                                        let found = prepared
                                            .detect_grids()
                                            .iter()
                                            .filter_map(|grid| grid.decode().ok())
                                            .map(|(_, text)| text)
                                            .next();
                                        if let Some(text) = found {
                                            if let Ok(mut guard) = code_slot.lock() {
                                                if *guard != text {
                                                    crate::alog::info(
                                                        "wanchun-cam",
                                                        &format!("识别到二维码：{text}"),
                                                    );
                                                    *guard = text;
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }))
                .map_err(|error| format!("set_image_listener 失败：{error}"))?;
        }

        let window = reader
            .window()
            .map_err(|error| format!("取 ANativeWindow 失败：{error}"))?;

        unsafe {
            let manager = ACameraManager_create();
            if manager.is_null() {
                return Err("ACameraManager_create 返回空".to_owned());
            }
            let mut ids: *mut CameraIdList = std::ptr::null_mut();
            if ACameraManager_getCameraIdList(manager, &mut ids) != 0 || ids.is_null() {
                ACameraManager_delete(manager);
                return Err("没有可用相机".to_owned());
            }
            let count = (*ids).num_cameras;
            if count <= 0 {
                ACameraManager_deleteCameraIdList(ids);
                ACameraManager_delete(manager);
                return Err("这台设备没有相机".to_owned());
            }
            let camera_id = *(*ids).camera_ids;
            let device_callbacks = DeviceCallbacks {
                context: std::ptr::null_mut(),
                on_disconnected: Some(on_disconnected),
                on_error: Some(on_error),
            };
            let mut device: *mut ACameraDevice = std::ptr::null_mut();
            let opened = ACameraManager_openCamera(manager, camera_id, &device_callbacks, &mut device);
            ACameraManager_deleteCameraIdList(ids);
            if opened != 0 || device.is_null() {
                ACameraManager_delete(manager);
                return Err(format!("打开相机失败（status {opened}）"));
            }

            let mut container: *mut ACaptureSessionOutputContainer = std::ptr::null_mut();
            ACaptureSessionOutputContainer_create(&mut container);
            let mut output: *mut ACaptureSessionOutput = std::ptr::null_mut();
            ACaptureSessionOutput_create(window.ptr().as_ptr().cast(), &mut output);
            ACaptureSessionOutputContainer_add(container, output);
            let mut target: *mut ACameraOutputTarget = std::ptr::null_mut();
            ACameraOutputTarget_create(window.ptr().as_ptr().cast(), &mut target);

            let session_callbacks = SessionCallbacks {
                context: std::ptr::null_mut(),
                on_closed: Some(on_closed),
                on_ready: Some(on_ready),
                on_active: Some(on_active),
            };
            let mut session: *mut ACameraCaptureSession = std::ptr::null_mut();
            let created =
                ACameraDevice_createCaptureSession(device, container, &session_callbacks, &mut session);
            let mut request: *mut ACaptureRequest = std::ptr::null_mut();
            ACameraDevice_createCaptureRequest(device, 1, &mut request);
            ACaptureRequest_addTarget(request, target);

            let started = if created == 0 && !session.is_null() {
                let mut requests = [request];
                let mut sequence = 0;
                ACameraCaptureSession_setRepeatingRequest(
                    session,
                    std::ptr::null(),
                    1,
                    requests.as_mut_ptr(),
                    &mut sequence,
                )
            } else {
                created
            };

            if started == 0 && !session.is_null() {
                while !stop.load(Ordering::Acquire) {
                    std::thread::sleep(Duration::from_millis(50));
                }
            }
            crate::alog::info(
                "wanchun-cam",
                &format!(
                    "预览停止，累计 {} 帧",
                    frames.load(Ordering::Relaxed)
                ),
            );

            if !session.is_null() {
                ACameraCaptureSession_close(session);
            }
            ACaptureRequest_free(request);
            ACameraOutputTarget_free(target);
            ACaptureSessionOutput_free(output);
            ACaptureSessionOutputContainer_free(container);
            ACameraDevice_close(device);
            ACameraManager_delete(manager);
            if started != 0 || session.is_null() {
                return Err(format!("相机预览启动失败（状态 {started}）"));
            }
            Ok(())
        }
    }

}

#[cfg(target_os = "android")]
pub fn grab() -> Result<GrabResult, String> {
    android::grab()
}

#[cfg(target_os = "android")]
pub fn start_preview() -> Result<(), String> {
    android::start_preview()
}

#[cfg(not(target_os = "android"))]
pub fn start_preview() -> Result<(), String> {
    Err("非 Android 环境，相机不可用".to_owned())
}

#[cfg(not(target_os = "android"))]
pub fn grab() -> Result<GrabResult, String> {
    Err("非 Android 环境，相机不可用".to_owned())
}
