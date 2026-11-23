package com.piliang.batch

import com.piliang.batch.shared.OfflineTable

/** 导出文件名：表名去掉扩展名，剔除文件名里的非法字符，统一加「-已填写」。 */
fun exportFileName(table: OfflineTable): String {
    val base = table.name.substringBeforeLast('.').trim()
    val safe = base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(60).trim()
    return "${safe.ifBlank { "批量入库" }}-已填写.xlsx"
}
