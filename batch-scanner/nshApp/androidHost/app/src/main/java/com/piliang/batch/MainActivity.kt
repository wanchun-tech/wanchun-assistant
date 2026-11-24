package com.piliang.batch

/**
 * 兼容旧入口：0.5.1 及更早的安装脚本、桌面快捷方式用的是
 * `com.piliang.batch/.MainActivity`，这里保留同名类，内部就是 NSH 宿主。
 */
class MainActivity : com.piliang.batch.host.MainActivity()
