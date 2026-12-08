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

/// 让相机帧在屏幕上正立所需的顺时针旋转角（0/90/180/270）。
///
/// 后置相机是「传感器安装方向 − 屏幕方向」：竖屏（`display = 0`）配 90° 安装的后摄要顺时针
/// 转 90°；手机横过来（`display = 90`）就不用转。前置相机是镜像，用到时得反过来加。
pub fn upright_rotation(sensor_orientation: i32, display_rotation: u32) -> u32 {
    let sensor = sensor_orientation.rem_euclid(360) as u32;
    (sensor + 360 - display_rotation % 360) % 360
}

/// `Y` 平面（行跨距 `row_stride` 可能大于宽度）按 `rotation` 顺时针旋转，得到正向灰度。
///
/// 返回 `(宽, 高, 像素)`，旋转后宽高互换。越界的取样点按黑处理，不 panic。
pub fn upright_luma(
    luma: &[u8],
    row_stride: usize,
    width: u32,
    height: u32,
    rotation: u32,
) -> (u32, u32, Vec<u8>) {
    let (w, h) = (width as usize, height as usize);
    // 行跨距只会大于等于宽度；防御一下，别拿它当 stride 之外的东西用。
    let stride = row_stride.max(w);
    let turn = rotation % 360;
    let (out_w, out_h) = if turn == 90 || turn == 270 {
        (h, w)
    } else {
        (w, h)
    };
    let mut out = vec![0u8; out_w * out_h];
    for y in 0..out_h {
        for x in 0..out_w {
            // 顺时针 90°：目标 (x, y) 来自源 (y, h-1-x)；180° 双向翻转；270° 是 90° 的逆。
            let (sx, sy) = match turn {
                90 => (y, h - 1 - x),
                180 => (w - 1 - x, h - 1 - y),
                270 => (w - 1 - y, x),
                _ => (x, y),
            };
            out[y * out_w + x] = luma.get(sy * stride + sx).copied().unwrap_or(0);
        }
    }
    (out_w as u32, out_h as u32, out)
}

/// 灰度转不透明的 RGBA（NSH 的预览像素缓冲要 RGBA）。
pub fn gray_to_rgba(gray: &[u8]) -> Vec<u8> {
    let mut rgba = vec![255u8; gray.len() * 4];
    for (index, value) in gray.iter().enumerate() {
        let at = index * 4;
        rgba[at] = *value;
        rgba[at + 1] = *value;
        rgba[at + 2] = *value;
    }
    rgba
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
    struct ACameraMetadata {
        _private: [u8; 0],
    }

    /// `ACameraMetadata_const_entry`（`NdkCameraMetadata.h`）：tag / type / count + 联合体指针。
    #[repr(C)]
    struct MetadataConstEntry {
        tag: u32,
        type_: u8,
        count: u32,
        data: *const u8,
    }

    // tag 0..4、type 4、padding、count 8..12、padding、指针 16..24。
    const _: () = assert!(std::mem::size_of::<MetadataConstEntry>() == 24);

    /// `ACAMERA_SENSOR_ORIENTATION` = `ACAMERA_SENSOR_START`(`0x000F0000`) + 14。
    const SENSOR_ORIENTATION_TAG: u32 = 0x000F_000E;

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
        fn ACameraManager_getCameraCharacteristics(
            manager: *mut c_void,
            camera_id: *const std::ffi::c_char,
            characteristics: *mut *mut ACameraMetadata,
        ) -> i32;
        fn ACameraMetadata_getConstEntry(
            metadata: *const ACameraMetadata,
            tag: u32,
            entry: *mut MetadataConstEntry,
        ) -> i32;
        fn ACameraMetadata_free(metadata: *mut ACameraMetadata);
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

    /// 传感器相对手机「自然竖屏」的安装角度（0/90/180/270）。
    /// 拿不到时按 90° 算：绝大多数手机后摄都是 90°，转不了也就是画面歪，不会崩。
    fn sensor_orientation(manager: *mut c_void, camera_id: *const std::ffi::c_char) -> i32 {
        unsafe {
            let mut metadata: *mut ACameraMetadata = std::ptr::null_mut();
            if ACameraManager_getCameraCharacteristics(manager, camera_id, &mut metadata) != 0
                || metadata.is_null()
            {
                return 90;
            }
            let mut entry: MetadataConstEntry = std::mem::zeroed();
            let found = ACameraMetadata_getConstEntry(metadata, SENSOR_ORIENTATION_TAG, &mut entry) == 0
                && entry.count >= 1
                && !entry.data.is_null();
            let value = if found {
                (entry.data as *const i32).read_unaligned()
            } else {
                90
            };
            ACameraMetadata_free(metadata);
            value
        }
    }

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
        let shared: Arc<(Mutex<Option<(Vec<u8>, usize)>>, Condvar)> = Arc::new((Mutex::new(None), Condvar::new()));
        let width = 1280i32;
        let height = 720i32;

        let mut reader = ImageReader::new(width, height, ImageFormat::YUV_420_888, 2)
            .map_err(|error| format!("AImageReader 创建失败：{error}"))?;

        {
            let shared = Arc::clone(&shared);
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(mut image)) = reader.acquire_next_image() {
                        // 行跨距未必等于宽度（对齐补齐），解码和预览都按实际跨距取行。
                        let stride = image
                            .plane_row_stride(0)
                            .ok()
                            .filter(|value| *value > 0)
                            .map(|value| value as usize)
                            .unwrap_or(width as usize);
                        if let Ok(data) = image.plane_data(0) {
                            let mut slot = shared.0.lock().expect("frame lock");
                            if slot.is_none() {
                                *slot = Some((data.to_vec(), stride));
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

            // 必须在删除 id 列表之前读特性：camera_id 指向列表里的字符串。
            let sensor = sensor_orientation(manager, camera_id);
            let display = crate::jni_bridge::display_rotation_degrees().unwrap_or(0);
            crate::alog::info(
                "wanchun-cam",
                &format!(
                    "传感器方向 {sensor}°，屏幕方向 {display}°，正向旋转 {}°",
                    super::upright_rotation(sensor, display)
                ),
            );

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
            // 最后一行不补齐时缓冲区是 (h-1)*stride + w，别按 stride*h 判，会误拒。
            let expected = (h as usize - 1) * luma.1 + w as usize;
            if luma.0.len() < expected {
                return Err(format!("帧数据不完整：{} < {expected}", luma.0.len()));
            }

            // 一次取帧也要摆正：横竖屏、传感器方向都折进 rotation。
            let rotation = super::upright_rotation(sensor, display);
            let (out_w, out_h, gray) = super::upright_luma(&luma.0, luma.1, w, h, rotation);
            if let Ok(mut slot) = frame_slot().lock() {
                *slot = Some((
                    out_w,
                    out_h,
                    Arc::from(super::gray_to_rgba(&gray).into_boxed_slice()),
                ));
            }

            // rqrr 解码（在摆正后的灰度图上，和预览同一坐标系）
            let gray = image::GrayImage::from_raw(out_w, out_h, gray)
                .ok_or_else(|| "灰度图构造失败".to_owned())?;
            let mut prepared = rqrr::PreparedImage::prepare(gray);
            let grids = prepared.detect_grids();
            let code = grids
                .iter()
                .filter_map(|grid| grid.decode().ok())
                .map(|(_, text)| text)
                .next();

            Ok(GrabResult {
                width: out_w,
                height: out_h,
                code: code.clone().unwrap_or_default(),
                note: if code.is_some() {
                    format!("相机 {out_w}x{out_h}（已拨正），识别到二维码")
                } else {
                    format!("相机 {out_w}x{out_h}（已拨正），帧已取到，未识别到二维码")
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

        let mut reader = ImageReader::new(width, height, ImageFormat::YUV_420_888, 3)
            .map_err(|error| format!("AImageReader 创建失败：{error}"))?;
        // 传感器方向要等拿到相机 id 才能读，而监听器要先挂上：用原子值把两者拆开。
        let sensor = Arc::new(std::sync::atomic::AtomicI32::new(90));
        {
            let counter = frames.clone();
            let slot = latest.clone();
            let code_slot = code.clone();
            let sensor = sensor.clone();
            // 屏幕方向会随横竖屏翻转：每 15 帧重读一次，不必每帧都过 JNI。
            let mut display = 0u32;
            let mut seen = 0u64;
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(mut image)) = reader.acquire_next_image() {
                        if seen % 15 == 0 {
                            display = crate::jni_bridge::display_rotation_degrees().unwrap_or(display);
                        }
                        seen = seen.wrapping_add(1);
                        let row_stride = image
                            .plane_row_stride(0)
                            .ok()
                            .filter(|value| *value > 0)
                            .map(|value| value as usize)
                            .unwrap_or(width as usize);
                        let Ok(data) = image.plane_data(0) else { return };
                        // 最后一行不补齐时缓冲区是 (h-1)*stride + w，别按 stride*h 判，会误拒。
                        let needed = (height as usize - 1) * row_stride + width as usize;
                        if data.len() < needed {
                            return;
                        }
                        // 一帧只摆正一次：预览和 rqrr 用同一张正向灰度图，
                        // 所以框里看到的方向就是实际解码的方向。
                        let rotation = super::upright_rotation(
                            sensor.load(Ordering::Relaxed),
                            display,
                        );
                        let (out_w, out_h, gray) =
                            super::upright_luma(data, row_stride, width as u32, height as u32, rotation);
                        if let Ok(mut guard) = slot.lock() {
                            *guard = Some((
                                out_w,
                                out_h,
                                Arc::from(super::gray_to_rgba(&gray).into_boxed_slice()),
                            ));
                        }
                        let frame_number = counter.fetch_add(1, Ordering::Relaxed);
                        // 每 3 帧解一次码，避免占满解码线程
                        if frame_number % 3 == 0 {
                            if let Some(gray) = image::GrayImage::from_raw(out_w, out_h, gray) {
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
            // 必须在删除 id 列表之前读特性：camera_id 指向列表里的字符串。
            let value = sensor_orientation(manager, camera_id);
            sensor.store(value, Ordering::Relaxed);
            let display = crate::jni_bridge::display_rotation_degrees().unwrap_or(0);
            crate::alog::info(
                "wanchun-cam",
                &format!(
                    "传感器方向 {value}°，屏幕方向 {display}°，正向旋转 {}°",
                    super::upright_rotation(value, display)
                ),
            );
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
