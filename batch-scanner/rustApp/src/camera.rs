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

/// 摆正之后的 `(宽, 高)`：顺时针 90°/270° 会把宽高互换。
pub fn upright_size(width: u32, height: u32, rotation: u32) -> (u32, u32) {
    match rotation % 360 {
        90 | 270 => (height, width),
        _ => (width, height),
    }
}

/// 顺时针 `turn` 度摆正时，目标 `(x, y)` 取自源图里的 `(sx, sy)`。
///
/// 预览（RGB）、灰度（rqrr 解码）和一次性取帧都只走这一个映射，
/// 所以「框里看到的那一点」和「解码用的那一点」是同一个点，横竖切换也不换算法。
#[inline]
fn source_at(turn: u32, x: usize, y: usize, width: usize, height: usize) -> (usize, usize) {
    match turn {
        90 => (y, height - 1 - x),
        180 => (width - 1 - x, height - 1 - y),
        270 => (width - 1 - y, x),
        _ => (x, y),
    }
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
    let (out_w, out_h) = upright_size(width, height, rotation);
    let (out_w, out_h) = (out_w as usize, out_h as usize);
    let mut out = vec![0u8; out_w * out_h];
    for y in 0..out_h {
        for x in 0..out_w {
            let (sx, sy) = source_at(turn, x, y, w, h);
            out[y * out_w + x] = luma.get(sy * stride + sx).copied().unwrap_or(0);
        }
    }
    (out_w as u32, out_h as u32, out)
}

/// 灰度转不透明的 RGBA（NSH 的预览像素缓冲要 RGBA）。
///
/// 相机路径已经直接出彩色（[`yuv_to_upright`]），这里留给只有 Y 的调用点
/// （测试、以后的图片解码）；相机内部的 U/V 缺失由 `chroma_at` 退成中性色度处理。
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

/// 一份 YUV_420_888 帧的三个平面：切片 + 各自的行跨距/像素跨距。
///
/// 跨距全部取自 `AImage` 自己报的值（`plane_row_stride` / `plane_pixel_stride`），
/// 而不是按 NV12/NV21 猜交错顺序：
///
/// * I420（三平面分开）：`pixel_stride = 1`，U、V 各占自己的平面；
/// * NV12/NV21（两平面，U/V 交错）：U、V 平面指向同一块缓冲的不同起点，`pixel_stride = 2`。
///
/// 两种排布在「按平面自己的起点 + 跨距取样」下是同一套代码，也不需要判断谁在前：
/// `YUV_420_888` 定义里平面 1 就是 Cb、平面 2 就是 Cr。
pub struct YuvFrame<'a> {
    pub y: &'a [u8],
    pub y_row_stride: usize,
    pub u: &'a [u8],
    pub u_row_stride: usize,
    pub u_pixel_stride: usize,
    pub v: &'a [u8],
    pub v_row_stride: usize,
    pub v_pixel_stride: usize,
    pub width: u32,
    pub height: u32,
}

/// 半分辨率色度平面上的一个样本：行 `sy / 2`、列 `sx / 2`，按该平面自己的跨距寻址。
/// 越界（设备给的缓冲比理论值短）按中性色度 128 处理，不 panic。
#[inline]
fn chroma_at(plane: &[u8], row_stride: usize, pixel_stride: usize, sx: usize, sy: usize) -> u8 {
    let index = (sy / 2) * row_stride + (sx / 2) * pixel_stride;
    plane.get(index).copied().unwrap_or(128)
}

/// YUV → RGB 的一组系数（8 位，limited/full range 都表达得下）。
///
/// 亮度先做 `(Y - y_sub) * y_mul`，再叠色度：
/// `R = luma + rv*Cr`、`G = luma + gu*Cb + gv*Cr`、`B = luma + bu*Cb`，
/// 其中 `Cb = U - 128`、`Cr = V - 128`。
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ColorMatrix {
    pub y_mul: f32,
    pub y_sub: f32,
    pub rv: f32,
    pub gu: f32,
    pub gv: f32,
    pub bu: f32,
}

impl ColorMatrix {
    /// 一个像素的 YUV → RGB（越界夹到 `0..=255`）。
    #[inline]
    pub fn rgb(&self, y: u8, u: u8, v: u8) -> (u8, u8, u8) {
        let luma = (f32::from(y) - self.y_sub) * self.y_mul;
        let cb = f32::from(u) - 128.0;
        let cr = f32::from(v) - 128.0;
        let r = luma + self.rv * cr;
        let g = luma + self.gu * cb + self.gv * cr;
        let b = luma + self.bu * cb;
        (clamp8(r), clamp8(g), clamp8(b))
    }
}

#[inline]
fn clamp8(value: f32) -> u8 {
    value.clamp(0.0, 255.0).round() as u8
}

/// BT.601 limited range（Y 16–235、Cb/Cr 16–240）：SD 相机的默认假设。
pub const BT601_LIMITED: ColorMatrix = ColorMatrix {
    y_mul: 1.164,
    y_sub: 16.0,
    rv: 1.596,
    gu: -0.392,
    gv: -0.813,
    bu: 2.017,
};

/// BT.709 limited range：720p 及以上的 HD 流。
pub const BT709_LIMITED: ColorMatrix = ColorMatrix {
    y_mul: 1.164,
    y_sub: 16.0,
    rv: 1.793,
    gu: -0.213,
    gv: -0.533,
    bu: 2.112,
};

/// BT.601 full range（Y 0–255）：设备确实给 full range 时换用它。
pub const BT601_FULL: ColorMatrix = ColorMatrix {
    y_mul: 1.0,
    y_sub: 0.0,
    rv: 1.402,
    gu: -0.344,
    gv: -0.714,
    bu: 1.772,
};

/// BT.709 full range。
pub const BT709_FULL: ColorMatrix = ColorMatrix {
    y_mul: 1.0,
    y_sub: 0.0,
    rv: 1.5748,
    gu: -0.1873,
    gv: -0.4681,
    bu: 1.8556,
};

/// 按分辨率挑 YUV→RGB 矩阵。
///
/// 依据与边界：
/// * NDK 的 `AImage` / `ACameraMetadata` 都没有「这一路 YUV 输出的 range / 色域」这个标签
///   （`COLOR_RANGE` 只在 MediaCodec 的 `MediaFormat` 里有），所以读不到设备实际值，只能按惯例选。
/// * Android 相机的 `YUV_420_888` 通行按 **limited range** 处理（AOSP 的 `YuvImage`、
///   CameraX 的 `YuvToRgbConverter` 都是 limited range 换算），所以默认走 limited range；
///   遇到确实输出 full range 的机器，把这里换成 [`BT601_FULL`] / [`BT709_FULL`] 即可。
/// * 色域按 H.273 / ITU-R 的惯例：短边 ≥ 720（即 720p 及以上）算 HD 走 BT.709，SD 走 BT.601。
///   本项目的预览流是 640×480（BT.601），一次性取帧是 1280×720（BT.709）。
pub fn color_matrix_for(width: u32, height: u32) -> ColorMatrix {
    if is_hd(width, height) {
        BT709_LIMITED
    } else {
        BT601_LIMITED
    }
}

/// [`color_matrix_for`] 选中的那组矩阵的名字，给日志用（真机上对颜色有疑问时先看这行）。
pub fn color_matrix_name(width: u32, height: u32) -> &'static str {
    if is_hd(width, height) {
        "BT.709 limited range"
    } else {
        "BT.601 limited range"
    }
}

/// 短边 ≥ 720（720p 及以上）算 HD。
fn is_hd(width: u32, height: u32) -> bool {
    width.min(height) >= 720
}

/// YUV_420_888 → 正向彩色 RGBA，同一遍里按同一映射产出正向灰度。
///
/// * 坐标映射与 [`upright_luma`] 共用 `source_at`：预览和解码是同一张图上的同一个点；
/// * `rgba` / `gray` 复用调用方传进来的缓冲，尺寸不符才重新分配（慢设备上不每帧新开大 Vec）；
/// * 返回 `(宽, 高)`，旋转 90°/270° 时宽高互换。
pub fn yuv_to_upright(
    frame: &YuvFrame<'_>,
    rotation: u32,
    matrix: ColorMatrix,
    rgba: &mut Vec<u8>,
    gray: &mut Vec<u8>,
) -> (u32, u32) {
    let (src_w, src_h) = (frame.width as usize, frame.height as usize);
    if src_w == 0 || src_h == 0 || frame.y.is_empty() {
        return (0, 0);
    }
    let turn = rotation % 360;
    let (out_w, out_h) = upright_size(frame.width, frame.height, rotation);
    let (out_w, out_h) = (out_w as usize, out_h as usize);
    // 尺寸对得上就不碰缓冲：每帧只覆盖 RGB、alpha 保持首次初始化的 255，
    // 慢设备上省下每帧一次 1.2 MB 的 memset。
    if rgba.len() != out_w * out_h * 4 {
        rgba.clear();
        rgba.resize(out_w * out_h * 4, 255);
    }
    if gray.len() != out_w * out_h {
        gray.clear();
        gray.resize(out_w * out_h, 0);
    }
    // 行跨距只会大于等于宽度；防御一下。
    let y_stride = frame.y_row_stride.max(src_w);
    for y in 0..out_h {
        for x in 0..out_w {
            let (sx, sy) = source_at(turn, x, y, src_w, src_h);
            let luma = frame.y.get(sy * y_stride + sx).copied().unwrap_or(0);
            let u = chroma_at(frame.u, frame.u_row_stride, frame.u_pixel_stride, sx, sy);
            let v = chroma_at(frame.v, frame.v_row_stride, frame.v_pixel_stride, sx, sy);
            let (r, g, b) = matrix.rgb(luma, u, v);
            let at = (y * out_w + x) * 4;
            rgba[at] = r;
            rgba[at + 1] = g;
            rgba[at + 2] = b;
            gray[y * out_w + x] = luma;
        }
    }
    (out_w as u32, out_h as u32)
}

/// 预览盒尺寸：在「可用宽 × 可用高」里按帧比例等比放下（Fit，不裁切）。
///
/// 横屏时高度是瓶颈、竖屏/窄高屏时宽度是瓶颈，都取同一个等比缩放 `scale`，
/// 所以横竖切换不换算法，任何一边不够就整体缩小，永远不会超出可用区域。
pub fn fit_box(avail_w: f32, avail_h: f32, frame_w: u32, frame_h: u32) -> (f32, f32) {
    if avail_w <= 0.0 || avail_h <= 0.0 || frame_w == 0 || frame_h == 0 {
        return (0.0, 0.0);
    }
    let scale = (avail_w / frame_w as f32).min(avail_h / frame_h as f32);
    (frame_w as f32 * scale, frame_h as f32 * scale)
}

/// 预览盒里「画面真正画在哪儿」：`Contain` 等比放下后的矩形 `(x, y, 宽, 高)`。
///
/// 盒子本身已按帧比例算（[`fit_box`]），正常情况下留白是 0；
/// 只有取整差出一两个像素时这里才有一点留白，映射仍按它算，不会错位。
pub fn fit_rect(box_w: f32, box_h: f32, frame_w: u32, frame_h: u32) -> (f32, f32, f32, f32) {
    let (w, h) = fit_box(box_w, box_h, frame_w, frame_h);
    ((box_w - w) * 0.5, (box_h - h) * 0.5, w, h)
}

/// 预览盒内一点（原点在盒子左上角）→ 帧像素坐标。
///
/// 先减掉 `Contain` 的上下/左右留白，再按画面矩形的缩放比换算；
/// 落在留白或盒外的点夹到帧边界内。
pub fn preview_point_to_frame(
    x: f32,
    y: f32,
    box_w: f32,
    box_h: f32,
    frame_w: u32,
    frame_h: u32,
) -> (f32, f32) {
    let (left, top, width, height) = fit_rect(box_w, box_h, frame_w, frame_h);
    if width <= 0.0 || height <= 0.0 {
        return (0.0, 0.0);
    }
    let fx = (x - left) / width * frame_w as f32;
    let fy = (y - top) / height * frame_h as f32;
    (fx.clamp(0.0, frame_w as f32), fy.clamp(0.0, frame_h as f32))
}

/// 引导框边长（点）：预览盒高的 62%，再用盒宽的 90% 兜一层，
/// 3:4、4:3 下都稳稳在框内，极窄的框上也不会比盒宽还宽。
pub fn guide_side(box_w: f32, box_h: f32) -> f32 {
    (box_h * 0.62).min(box_w * 0.9).max(0.0)
}

/// 引导框在「帧像素」坐标系里的矩形 `(x, y, 宽, 高)`。
///
/// 换算口径与 [`preview_point_to_frame`] 相同：盒子居中、引导框在盒子里居中，
/// 所以中心点用同一个映射，边长按画面矩形的缩放比折回帧像素。
/// 解码仍然扫整张正向灰度图（引导框是它的子区域，不会漏），
/// 这个函数用来核对「框里那一块」在帧里的确切位置。
pub fn guide_rect_in_frame(
    box_w: f32,
    box_h: f32,
    frame_w: u32,
    frame_h: u32,
) -> (f32, f32, f32, f32) {
    let (_, _, rect_w, rect_h) = fit_rect(box_w, box_h, frame_w, frame_h);
    let side = guide_side(box_w, box_h);
    if rect_w <= 0.0 || rect_h <= 0.0 || side <= 0.0 {
        return (0.0, 0.0, 0.0, 0.0);
    }
    let (cx, cy) = preview_point_to_frame(
        box_w * 0.5,
        box_h * 0.5,
        box_w,
        box_h,
        frame_w,
        frame_h,
    );
    // Contain 下横竖缩放比相同，取宽的比值即可。
    let side_in_frame = side * (frame_w as f32 / rect_w);
    (
        cx - side_in_frame * 0.5,
        cy - side_in_frame * 0.5,
        side_in_frame,
        side_in_frame,
    )
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use ndk::media::image_reader::{AcquireResult, Image, ImageFormat, ImageReader};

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

    /// `ACameraMetadata_const_entry`（`NdkCameraMetadata.h`）：tag / type / count + 一个联合体
    /// （`uint8*`、`int32*`、`float*`、`int64*`、`double*`、`ACameraMetadata_rational*`）。
    /// 联合体里全是指针，所以这里用 `*const u8` 表示它：大小和指针对齐均一致。
    #[repr(C)]
    struct MetadataConstEntry {
        tag: u32,
        type_: u8,
        count: u32,
        data: *const u8,
    }

    // 布局按 ABI 推导，不把 64 位下的 24 写死：头文件里这个结构体没有 `#pragma pack`，
    // 按自然对齐排：tag 0..4、type 4..5、（填充）、count 8..12、（按指针对齐填充）、data。
    //   64 位 ABI（arm64-v8a / x86_64）：8 + 4 → 补到 16，data 16..24，size 24
    //   32 位 ABI（armeabi-v7a / x86）  ：8 + 4 → 12，    data 12..16，size 16
    // 本项目默认只打 64 位包，但这组断言对任何指针宽度都成立，改成 32 位也不用动。
    const PTR_SIZE: usize = std::mem::size_of::<*const u8>();
    const PTR_ALIGN: usize = std::mem::align_of::<*const u8>();
    const DATA_OFFSET: usize = (8 + 4 + PTR_ALIGN - 1) & !(PTR_ALIGN - 1);
    const _: () = assert!(std::mem::offset_of!(MetadataConstEntry, tag) == 0);
    const _: () = assert!(std::mem::offset_of!(MetadataConstEntry, type_) == 4);
    const _: () = assert!(std::mem::offset_of!(MetadataConstEntry, count) == 8);
    const _: () = assert!(std::mem::offset_of!(MetadataConstEntry, data) == DATA_OFFSET);
    const _: () = assert!(std::mem::size_of::<MetadataConstEntry>() == DATA_OFFSET + PTR_SIZE);
    const _: () = assert!(std::mem::align_of::<MetadataConstEntry>() == PTR_ALIGN);

    /// `ACAMERA_SENSOR_ORIENTATION` = `ACAMERA_SENSOR_START`(`0x000E0000`) + 14 = `0x000E000E`。
    ///
    /// 不要写成 `0x000F000E`：`0x000F0000` 是 `ACAMERA_SENSOR_INFO_START`，是另一族标签，
    /// 那里的 +14 是 `ACAMERA_SENSOR_INFO_BINNING_FACTOR`（`int32[2]`，NDK
    /// `system/media/camera/include/system/camera_metadata_tags.h` 里那一行），
    /// 不是曝光区间：`ACAMERA_SENSOR_INFO_EXPOSURE_TIME_RANGE` 是这一族的 +3
    /// （`0x000F0003`，`int64[2]`）。
    ///
    /// 写错的后果是确定的：binning factor 也是 `int32`，`type_ == ACAMERA_TYPE_INT32`
    /// 这道校验拦不住，读到的 1（或 2）会被当成传感器安装角，`upright_rotation`
    /// 算出 1°（或 2°），`upright_luma` / `source_at` 走 `_` 默认分支、一个像素也不转，
    /// 画面就一直是歪的（只有取不到标签时才靠 90° 兜底）。
    /// 换句话说：这个数字错，方向必然错。
    ///
    /// 数值对过 NDK 头文件在 aarch64 / arm / x86_64 三份绑定里的取值，都是 917518（`0x000E000E`）。
    const SENSOR_ORIENTATION_TAG: u32 = 0x000E_000E;

    /// `ACAMERA_TYPE_INT32`（`camera_metadata_enum_acamera_type`）：方向这个标签的类型。
    const ACAMERA_TYPE_INT32: u8 = 1;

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

    /// 跨距的防御读取：API 报错或报 0 时用 `fallback`，绝不把 0 当跨距。
    fn stride_or(value: Option<i32>, fallback: usize) -> usize {
        value
            .filter(|value| *value > 0)
            .map(|value| value as usize)
            .unwrap_or(fallback)
    }

    /// 借出 `AImage` 的三个平面（回调里用完即弃，不拷）。
    ///
    /// U/V 拿不到时给空切片（[`chroma_at`] 会退成中性色度 128 = 灰度）：
    /// 宁可少点颜色，不能让整帧丢。
    fn borrow_planes<'a>(image: &'a Image, width: u32, height: u32) -> Option<YuvFrame<'a>> {
        let y = image.plane_data(0).ok()?;
        let u: &[u8] = image.plane_data(1).ok().unwrap_or_default();
        let v: &[u8] = image.plane_data(2).ok().unwrap_or_default();
        // 像素跨距：I420 为 1，NV12/NV21 为 2（U/V 交错），按设备报的值用。
        let u_pixel_stride = stride_or(image.plane_pixel_stride(1).ok(), 1);
        let v_pixel_stride = stride_or(image.plane_pixel_stride(2).ok(), 1);
        let u_row_fallback = (width as usize).div_ceil(2) * u_pixel_stride;
        let v_row_fallback = (width as usize).div_ceil(2) * v_pixel_stride;
        Some(YuvFrame {
            y,
            y_row_stride: stride_or(image.plane_row_stride(0).ok(), width as usize),
            u,
            u_row_stride: stride_or(image.plane_row_stride(1).ok(), u_row_fallback),
            u_pixel_stride,
            v,
            v_row_stride: stride_or(image.plane_row_stride(2).ok(), v_row_fallback),
            v_pixel_stride,
            width,
            height,
        })
    }

    /// 一帧 → 正向彩色 RGBA + 正向灰度（复用 `rgba` / `gray` 缓冲）。
    ///
    /// 转换在相机的监听线程上做，不占主线程；拿不到帧（或算出来是 0 尺寸）时返回 `None`，
    /// 调用方就不往 UI 发这一帧（不发比发一帧 0×0 安全）。
    fn upright_frame(
        image: &Image,
        width: u32,
        height: u32,
        rotation: u32,
        rgba: &mut Vec<u8>,
        gray: &mut Vec<u8>,
    ) -> Option<(u32, u32)> {
        let frame = borrow_planes(image, width, height)?;
        let matrix = color_matrix_for(width, height);
        let (out_w, out_h) = yuv_to_upright(&frame, rotation, matrix, rgba, gray);
        (out_w > 0 && out_h > 0 && !rgba.is_empty()).then_some((out_w, out_h))
    }

    /// 一次性取帧用：`AImage` 一释放平面数据就失效，所以先把三个平面连同跨距拷一份出来。
    #[derive(Clone)]
    struct OwnedYuv {
        y: Vec<u8>,
        y_row_stride: usize,
        u: Vec<u8>,
        u_row_stride: usize,
        u_pixel_stride: usize,
        v: Vec<u8>,
        v_row_stride: usize,
        v_pixel_stride: usize,
        width: u32,
        height: u32,
    }

    impl OwnedYuv {
        fn frame(&self) -> YuvFrame<'_> {
            YuvFrame {
                y: &self.y,
                y_row_stride: self.y_row_stride,
                u: &self.u,
                u_row_stride: self.u_row_stride,
                u_pixel_stride: self.u_pixel_stride,
                v: &self.v,
                v_row_stride: self.v_row_stride,
                v_pixel_stride: self.v_pixel_stride,
                width: self.width,
                height: self.height,
            }
        }
    }

    /// 拷一份三平面（连同跨距），给监听器之外的代码用。
    fn copy_planes(image: &Image, width: u32, height: u32) -> Option<OwnedYuv> {
        let planes = borrow_planes(image, width, height)?;
        Some(OwnedYuv {
            y: planes.y.to_vec(),
            y_row_stride: planes.y_row_stride,
            u: planes.u.to_vec(),
            u_row_stride: planes.u_row_stride,
            u_pixel_stride: planes.u_pixel_stride,
            v: planes.v.to_vec(),
            v_row_stride: planes.v_row_stride,
            v_pixel_stride: planes.v_pixel_stride,
            width: planes.width,
            height: planes.height,
        })
    }

    /// 传感器相对手机「自然竖屏」的安装角度（0/90/180/270）。
    /// 拿不到时按 90° 算：绝大多数手机后摄都是 90°；宁可画面歪，不能崩。
    fn sensor_orientation(manager: *mut c_void, camera_id: *const std::ffi::c_char) -> i32 {
        unsafe {
            let mut metadata: *mut ACameraMetadata = std::ptr::null_mut();
            if ACameraManager_getCameraCharacteristics(manager, camera_id, &mut metadata) != 0
                || metadata.is_null()
            {
                return 90;
            }
            let mut entry: MetadataConstEntry = std::mem::zeroed();
            // 类型也核对一下：万一标签落在别的区间（int64/float），按 int32 读会得到垃圾值。
            let found = ACameraMetadata_getConstEntry(metadata, SENSOR_ORIENTATION_TAG, &mut entry) == 0
                && entry.type_ == ACAMERA_TYPE_INT32
                && entry.count >= 1
                && !entry.data.is_null();
            let value = if found {
                // 平面数据不一定按 4 字节对齐，读未对齐地址。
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
        // 监听器里要把三个平面（Y/U/V）拷出来一段，不能等离开回调再用 `AImage`。
        let shared: Arc<(Mutex<Option<OwnedYuv>>, Condvar)> =
            Arc::new((Mutex::new(None), Condvar::new()));
        let width = 1280i32;
        let height = 720i32;

        let mut reader = ImageReader::new(width, height, ImageFormat::YUV_420_888, 2)
            .map_err(|error| format!("AImageReader 创建失败：{error}"))?;

        {
            let shared = Arc::clone(&shared);
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(image)) = reader.acquire_next_image() {
                        if let Some(planes) = copy_planes(&image, width as u32, height as u32) {
                            let mut slot = shared.0.lock().expect("frame lock");
                            if slot.is_none() {
                                *slot = Some(planes);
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
            crate::alog::info(
                "wanchun-cam",
                &format!(
                    "一次性取帧 {width}x{height}，YUV→RGB 用 {}（limited range 假设）",
                    color_matrix_name(width as u32, height as u32)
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
            let mut planes = None;
            while Instant::now() < deadline {
                let slot = shared.0.lock().expect("frame lock");
                if slot.is_some() {
                    planes = slot.clone();
                    break;
                }
                let (slot, timeout) = shared
                    .1
                    .wait_timeout(slot, Duration::from_millis(200))
                    .expect("frame wait");
                if slot.is_some() {
                    planes = slot.clone();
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

            let Some(planes) = planes else {
                return Err("相机已打开，但 3 秒内没拿到帧".to_owned());
            };

            let (w, h) = (width as u32, height as u32);
            // 最后一行不补齐时缓冲区是 (h-1)*stride + w，别按 stride*h 判，会误拒。
            let expected = (h as usize - 1) * planes.y_row_stride + w as usize;
            if planes.y.len() < expected {
                return Err(format!("帧数据不完整：{} < {expected}", planes.y.len()));
            }

            // 一次取帧也摆正：横竖屏、传感器方向都折进 rotation；
            // 彩色预览和 rqrr 解码用的是同一张摆正后的图（同一套 `source_at` 映射）。
            let rotation = super::upright_rotation(sensor, display);
            let mut rgba = Vec::new();
            let mut gray = Vec::new();
            let (out_w, out_h) = super::yuv_to_upright(
                &planes.frame(),
                rotation,
                super::color_matrix_for(w, h),
                &mut rgba,
                &mut gray,
            );
            if let Ok(mut slot) = frame_slot().lock() {
                *slot = Some((out_w, out_h, Arc::from(rgba.into_boxed_slice())));
            }

            // rqrr 只吃灰度（用摆正后的 Y，不看彩色，避开颜色换算带来的解码回归）。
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
            // 转换缓冲只在会话开头分配一次，每帧复用（慢设备上别每帧新开几 MB）。
            let mut rgba: Vec<u8> = Vec::new();
            let mut gray: Vec<u8> = Vec::new();
            reader
                .set_image_listener(Box::new(move |reader| {
                    if let Ok(AcquireResult::Image(image)) = reader.acquire_next_image() {
                        if seen % 15 == 0 {
                            display = crate::jni_bridge::display_rotation_degrees().unwrap_or(display);
                        }
                        seen = seen.wrapping_add(1);
                        // 先粗查 Y 平面长度（最后一行不补齐时是 (h-1)*stride + w），不够就不浪费时间转。
                        let row_stride = stride_or(image.plane_row_stride(0).ok(), width as usize);
                        let needed = (height as usize - 1) * row_stride + width as usize;
                        if image.plane_data(0).map(|y| y.len()).unwrap_or(0) < needed {
                            return;
                        }
                        // 一帧只摆正一次：彩色预览和 rqrr 用同一套 `source_at` 映射，
                        // 所以框里看到的方向就是实际解码的方向，颜色也不会和解码坐标错位。
                        let rotation = super::upright_rotation(
                            sensor.load(Ordering::Relaxed),
                            display,
                        );
                        let Some((out_w, out_h)) = upright_frame(
                            &image,
                            width as u32,
                            height as u32,
                            rotation,
                            &mut rgba,
                            &mut gray,
                        ) else {
                            return;
                        };
                        // 每帧要拿走一份像素给 UI（NSH 的 ImageSrc 要 owned `Arc<[u8]>`），
                        // 这一份拷贝是免不了的；转换本身用的还是上面那两个复用缓冲。
                        if let Ok(mut guard) = slot.lock() {
                            *guard = Some((out_w, out_h, Arc::from(rgba.as_slice())));
                        }
                        let frame_number = counter.fetch_add(1, Ordering::Relaxed);
                        // 每 3 帧解一次码，避免占满解码线程；解码只用 Y 灰度。
                        if frame_number % 3 == 0 {
                            // rqrr 要吃 owned 的 GrayImage，拷一份（灰度缓冲留给下一帧复用）。
                            if let Some(gray_image) = image::GrayImage::from_raw(out_w, out_h, gray.to_vec()) {
                                let mut prepared = rqrr::PreparedImage::prepare(gray_image);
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
            crate::alog::info(
                "wanchun-cam",
                &format!(
                    "预览流 {width}x{height}，YUV→RGB 用 {}（limited range 假设）",
                    color_matrix_name(width as u32, height as u32)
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
