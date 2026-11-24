//! 相机：先验证 NDK Camera2 的链接与设备枚举，帧管线随后接上。
//!
//! 这里只声明用到的最小 C 接口（`libcamera2ndk.so`），验证 `nsh package` 的
//! Rust 链接参数能不能找到它；真正的 AImageReader 取帧在下一步。

#[cfg(target_os = "android")]
use std::ffi::c_void;

#[cfg(target_os = "android")]
#[repr(C)]
pub struct CameraIdList {
    pub num_cameras: i32,
    pub camera_ids: *mut *const std::ffi::c_char,
}

#[cfg(target_os = "android")]
#[link(name = "camera2ndk")]
unsafe extern "C" {
    fn ACameraManager_create() -> *mut c_void;
    fn ACameraManager_delete(manager: *mut c_void);
    fn ACameraManager_getCameraIdList(
        manager: *mut c_void,
        list: *mut *mut CameraIdList,
    ) -> i32;
    fn ACameraManager_deleteCameraIdList(list: *mut CameraIdList);
}

/// 枚举相机数量；失败返回错误说明。可在模拟器上跑（没有相机时应为 0）。
#[cfg(target_os = "android")]
pub fn probe() -> Result<usize, String> {
    unsafe {
        let manager = ACameraManager_create();
        if manager.is_null() {
            return Err("ACameraManager_create 返回空".to_owned());
        }
        let mut list: *mut CameraIdList = std::ptr::null_mut();
        let status = ACameraManager_getCameraIdList(manager, &mut list);
        if status != 0 || list.is_null() {
            ACameraManager_delete(manager);
            return Err(format!("getCameraIdList 失败（status {status}）"));
        }
        let count = (*list).num_cameras.max(0) as usize;
        ACameraManager_deleteCameraIdList(list);
        ACameraManager_delete(manager);
        Ok(count)
    }
}

#[cfg(not(target_os = "android"))]
pub fn probe() -> Result<usize, String> {
    Err("非 Android 环境，camera2ndk 不可用".to_owned())
}
