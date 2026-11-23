package com.piliang.batch.prov

/**
 * 内置设备清单（希卡立 X1 生命体征 + L4P 跌倒），数据与
 * wanchun-ble-prov/lib/data/device_lists.dart 一致：岱岳颐养服务中心 2/3/3A/5 楼。
 * 由工具脚本从台账生成，请勿手改。
 */
enum class HicarayKind(val label: String, val short: String, val filterLabel: String) {
    X1("生命体征 X1", "X1", "生命体征"),
    L4P("跌倒 L4P", "L4P", "跌倒监测"),
}

data class BedDevice(val code: String, val bed: String)

data class RoomDevices(val room: String, val x1: List<BedDevice>, val l4p: List<BedDevice>) {
    val codes: List<String> get() = x1.map { it.code } + l4p.map { it.code }
    val label: String get() = "$room（${codes.size} 台）"
}

data class FloorDevices(val name: String, val rooms: List<RoomDevices>) {
    val codes: List<String> get() = rooms.flatMap { it.codes }
    val x1Count: Int get() = rooms.sumOf { it.x1.size }
    val l4pCount: Int get() = rooms.sumOf { it.l4p.size }
}

data class DeviceLocation(
    val floor: String,
    val room: String,
    val kind: HicarayKind,
    val floorIndex: Int,
    val roomIndex: Int,
    val bed: String = "",
) {
    val spotLabel: String get() = if (bed.isEmpty()) room else "$room · ${bed}床"
    val fullLabel: String get() = "$floor $spotLabel · ${kind.label}"
    val shortLabel: String get() = "$spotLabel · ${kind.label}"
    val taskLabel: String get() = if (bed.isEmpty()) "$room · ${kind.short}" else "$room-${bed}床 · ${kind.short}"
    val sortKey: String
        get() = floorIndex.toString().padStart(2, '0') +
            roomIndex.toString().padStart(3, '0') +
            (if (bed.isEmpty()) "00" else bed.padStart(2, '0')) +
            kind.ordinal
}

val kFloorDevices: List<FloorDevices> = listOf(
    FloorDevices("2楼", listOf(
        RoomDevices("201", listOf(BedDevice("X1_S01B06N818", "1"), BedDevice("X1_S01B06N829", "2"), BedDevice("X1_S01B06N833", "3"), BedDevice("X1_S01B06N831", "5")), listOf(BedDevice("L4P_S02B03N662", ""))),
        RoomDevices("202", listOf(BedDevice("X1_S01B06N817", "1"), BedDevice("X1_S01B06N823", "2")), listOf(BedDevice("L4P_S02B03N663", ""))),
        RoomDevices("203", listOf(BedDevice("X1_S01B06N841", "1"), BedDevice("X1_S01B06N856", "2")), listOf(BedDevice("L4P_S02B03N604", ""))),
        RoomDevices("205", listOf(BedDevice("X1_S01B06N855", "1"), BedDevice("X1_S01B06N838", "2"), BedDevice("X1_S01B06N850", "3"), BedDevice("X1_S01B06N827", "5")), listOf(BedDevice("L4P_S02B03N628", ""))),
        RoomDevices("206", listOf(BedDevice("X1_S01B06N852", "1"), BedDevice("X1_S01B06N849", "2"), BedDevice("X1_S01B06N853", "3"), BedDevice("X1_S01B06N840", "5")), listOf(BedDevice("L4P_S02B03N624", ""))),
        RoomDevices("207", listOf(BedDevice("X1_S01B06N854", "1"), BedDevice("X1_S01B06N843", "2")), listOf(BedDevice("L4P_S02B03N608", ""))),
        RoomDevices("208", listOf(BedDevice("X1_S01B06N842", "1"), BedDevice("X1_S01B06N844", "2")), listOf(BedDevice("L4P_S02B03N623", ""))),
        RoomDevices("209", listOf(BedDevice("X1_S01B06N847", "1"), BedDevice("X1_S01B06N848", "2")), listOf(BedDevice("L4P_S02B03N492", ""))),
        RoomDevices("210", listOf(BedDevice("X1_S01B06N851", "1"), BedDevice("X1_S01B06N846", "2")), listOf(BedDevice("L4P_S02B03N634", ""))),
        RoomDevices("211", listOf(), listOf(BedDevice("L4P_S02B03N523", ""))),
        RoomDevices("212", listOf(), listOf(BedDevice("L4P_S02B03N506", ""))),
        RoomDevices("213", listOf(), listOf(BedDevice("L4P_S02B03N522", ""))),
        RoomDevices("215", listOf(), listOf(BedDevice("L4P_S02B03N511", ""))),
        RoomDevices("216", listOf(), listOf(BedDevice("L4P_S02B03N502", ""))),
        RoomDevices("217", listOf(), listOf(BedDevice("L4P_S02B03N504", ""))),
        RoomDevices("218", listOf(), listOf(BedDevice("L4P_S02B03N537", ""))),
    )),
    FloorDevices("3楼", listOf(
        RoomDevices("301", listOf(BedDevice("X1_S01B06N814", "1"), BedDevice("X1_S01B06N815", "2"), BedDevice("X1_S01B06N806", "3"), BedDevice("X1_S01B06N802", "5")), listOf(BedDevice("L4P_S02B03N518", ""))),
        RoomDevices("302", listOf(BedDevice("X1_S01B06N805", "1"), BedDevice("X1_S01B06N804", "2")), listOf(BedDevice("L4P_S02B03N530", ""))),
        RoomDevices("303", listOf(BedDevice("X1_S01B06N803", "1"), BedDevice("X1_S01B06N794", "2")), listOf(BedDevice("L4P_S02B03N532", ""))),
        RoomDevices("305", listOf(BedDevice("X1_S01B06N785", "1"), BedDevice("X1_S01B06N809", "2")), listOf(BedDevice("L4P_S02B03N473", ""))),
        RoomDevices("306", listOf(BedDevice("X1_S01B06N807", "1"), BedDevice("X1_S01B06N795", "2")), listOf(BedDevice("L4P_S02B03N503", ""))),
        RoomDevices("307", listOf(BedDevice("X1_S01B06N796", "1"), BedDevice("X1_S01B06N808", "2")), listOf(BedDevice("L4P_S02B03N487", ""))),
        RoomDevices("308", listOf(BedDevice("X1_S01B06N920", "1"), BedDevice("X1_S01B06N813", "2")), listOf(BedDevice("L4P_S02B03N533", ""))),
        RoomDevices("309", listOf(BedDevice("X1_S01B06N784", "1"), BedDevice("X1_S01B06N786", "2"), BedDevice("X1_S01B06N918", "3"), BedDevice("X1_S01B06N917", "5")), listOf(BedDevice("L4P_S02B03N472", ""))),
        RoomDevices("310", listOf(BedDevice("X1_S01B06N779", "1"), BedDevice("X1_S01B06N797", "2"), BedDevice("X1_S01B06N919", "3"), BedDevice("X1_S01B06N830", "5")), listOf(BedDevice("L4P_S02B03N541", ""))),
        RoomDevices("311", listOf(BedDevice("X1_S01B06N791", "1"), BedDevice("X1_S01B06N790", "2")), listOf(BedDevice("L4P_S02B03N539", ""))),
        RoomDevices("312", listOf(BedDevice("X1_S01B06N788", "1"), BedDevice("X1_S01B06N816", "2")), listOf(BedDevice("L4P_S02B03N476", ""))),
        RoomDevices("313", listOf(BedDevice("X1_S01B06N800", "1"), BedDevice("X1_S01B06N783", "2")), listOf(BedDevice("L4P_S02B03N513", ""))),
        RoomDevices("315", listOf(BedDevice("X1_S01B06N781", "1"), BedDevice("X1_S01B06N777", "2")), listOf(BedDevice("L4P_S02B03N524", ""))),
        RoomDevices("316", listOf(BedDevice("X1_S01B06N801", "1"), BedDevice("X1_S01B06N828", "2")), listOf(BedDevice("L4P_S02B03N499", ""))),
        RoomDevices("317", listOf(BedDevice("X1_S01B06N836", "1"), BedDevice("X1_S01B06N789", "2")), listOf(BedDevice("L4P_S02B03N505", ""))),
        RoomDevices("318", listOf(BedDevice("X1_S01B06N780", "1"), BedDevice("X1_S01B06N782", "2"), BedDevice("X1_S01B06N787", "3")), listOf(BedDevice("L4P_S02B03N475", ""))),
        RoomDevices("319", listOf(BedDevice("X1_S01B06N798", "1"), BedDevice("X1_S01B06N799", "2"), BedDevice("X1_S01B06N832", "3")), listOf()),
        RoomDevices("320", listOf(BedDevice("X1_S01B06N812", "1"), BedDevice("X1_S01B06N819", "2"), BedDevice("X1_S01B06N834", "3")), listOf()),
    )),
    FloorDevices("3A楼", listOf(
        RoomDevices("3A01", listOf(BedDevice("X1_S01B06N772", "1"), BedDevice("X1_S01B06N773", "2"), BedDevice("X1_S01B06N774", "3"), BedDevice("X1_S01B06N775", "5")), listOf(BedDevice("L4P_S02B03N466", ""))),
        RoomDevices("3A02", listOf(BedDevice("X1_S01B06N776", "1"), BedDevice("X1_S01B06N767", "2")), listOf(BedDevice("L4P_S02B03N456", ""))),
        RoomDevices("3A03", listOf(BedDevice("X1_S01B06N768", "1"), BedDevice("X1_S01B06N769", "2")), listOf(BedDevice("L4P_S02B03N510", ""))),
        RoomDevices("3A05", listOf(BedDevice("X1_S01B06N770", "1"), BedDevice("X1_S01B06N771", "2")), listOf(BedDevice("L4P_S02B03N455", ""))),
        RoomDevices("3A06", listOf(BedDevice("X1_S01B06N760", "1"), BedDevice("X1_S01B06N761", "2")), listOf(BedDevice("L4P_S02B03N529", ""))),
        RoomDevices("3A07", listOf(BedDevice("X1_S01B06N759", "1"), BedDevice("X1_S01B06N758", "2")), listOf(BedDevice("L4P_S02B03N453", ""))),
        RoomDevices("3A08", listOf(BedDevice("X1_S01B06N757", "1"), BedDevice("X1_S01B06N766", "2")), listOf(BedDevice("L4P_S02B03N494", ""))),
        RoomDevices("3A09", listOf(BedDevice("X1_S01B06N765", "1"), BedDevice("X1_S01B06N764", "2"), BedDevice("X1_S01B06N763", "3"), BedDevice("X1_S01B06N762", "5")), listOf(BedDevice("L4P_S02B03N514", ""))),
        RoomDevices("3A10", listOf(BedDevice("X1_S01B06N751", "1"), BedDevice("X1_S01B06N750", "2"), BedDevice("X1_S01B06N749", "3"), BedDevice("X1_S01B06N748", "5")), listOf(BedDevice("L4P_S02B03N536", ""))),
        RoomDevices("3A11", listOf(BedDevice("X1_S01B06N747", "1"), BedDevice("X1_S01B06N756", "2")), listOf(BedDevice("L4P_S02B03N474", ""))),
        RoomDevices("3A12", listOf(BedDevice("X1_S01B06N755", "1"), BedDevice("X1_S01B06N754", "2")), listOf(BedDevice("L4P_S02B03N495", ""))),
        RoomDevices("3A13", listOf(BedDevice("X1_S01B06N752", "1"), BedDevice("X1_S01B06N753", "2")), listOf(BedDevice("L4P_S02B03N515", ""))),
        RoomDevices("3A15", listOf(BedDevice("X1_S01B06N740", "1"), BedDevice("X1_S01B06N741", "2")), listOf(BedDevice("L4P_S02B03N493", ""))),
        RoomDevices("3A16", listOf(BedDevice("X1_S01B06N738", "1"), BedDevice("X1_S01B06N739", "2")), listOf(BedDevice("L4P_S02B03N519", ""))),
        RoomDevices("3A17", listOf(BedDevice("X1_S01B06N746", "1"), BedDevice("X1_S01B06N737", "2")), listOf(BedDevice("L4P_S02B03N534", ""))),
        RoomDevices("3A18", listOf(BedDevice("X1_S01B06N744", "1"), BedDevice("X1_S01B06N745", "2")), listOf(BedDevice("L4P_S02B03N497", ""))),
        RoomDevices("3A19", listOf(BedDevice("X1_S01B06N742", "1"), BedDevice("X1_S01B06N743", "2")), listOf(BedDevice("L4P_S02B03N520", ""))),
        RoomDevices("3A20", listOf(BedDevice("X1_S01B06N913", "1"), BedDevice("X1_S01B06N912", "2")), listOf(BedDevice("L4P_S02B03N501", ""))),
        RoomDevices("3A21", listOf(BedDevice("X1_S01B06N915", "1"), BedDevice("X1_S01B06N914", "2")), listOf(BedDevice("L4P_S02B03N498", ""))),
        RoomDevices("3A22", listOf(BedDevice("X1_S01B06N916", "1"), BedDevice("X1_S01B06N826", "2")), listOf(BedDevice("L4P_S02B03N540", ""))),
        RoomDevices("3A23", listOf(BedDevice("X1_S01B06N778", "1"), BedDevice("X1_S01B06N820", "2")), listOf(BedDevice("L4P_S02B03N500", ""))),
        RoomDevices("3A25", listOf(BedDevice("X1_S01B06N835", "1"), BedDevice("X1_S01B06N793", "2")), listOf(BedDevice("L4P_S02B03N490", ""))),
        RoomDevices("3A26", listOf(BedDevice("X1_S01B06N824", "1"), BedDevice("X1_S01B06N825", "2")), listOf(BedDevice("L4P_S02B03N521", ""))),
        RoomDevices("3A27", listOf(BedDevice("X1_S01B06N811", "1"), BedDevice("X1_S01B06N792", "2")), listOf(BedDevice("L4P_S02B03N525", ""))),
        RoomDevices("3A28", listOf(BedDevice("X1_S01B06N822", "1"), BedDevice("X1_S01B06N821", "2"), BedDevice("X1_S01B06N810", "3")), listOf()),
        RoomDevices("3A29", listOf(BedDevice("X1_S01B06N845", "1"), BedDevice("X1_S01B06N839", "2")), listOf(BedDevice("L4P_S02B03N610", ""))),
    )),
    FloorDevices("5楼", listOf(
        RoomDevices("501", listOf(BedDevice("X1_S01B06N872", "1"), BedDevice("X1_S01B06N873", "2"), BedDevice("X1_S01B06N874", "3"), BedDevice("X1_S01B06N875", "5")), listOf(BedDevice("L4P_S02B03N463", ""))),
        RoomDevices("502", listOf(BedDevice("X1_S01B06N876", "1"), BedDevice("X1_S01B06N867", "2")), listOf(BedDevice("L4P_S02B03N528", ""))),
        RoomDevices("503", listOf(BedDevice("X1_S01B06N868", "1"), BedDevice("X1_S01B06N869", "2")), listOf(BedDevice("L4P_S02B03N488", ""))),
        RoomDevices("505", listOf(BedDevice("X1_S01B06N870", "1"), BedDevice("X1_S01B06N871", "2")), listOf(BedDevice("L4P_S02B03N509", ""))),
        RoomDevices("506", listOf(BedDevice("X1_S01B06N857", "1"), BedDevice("X1_S01B06N858", "2")), listOf(BedDevice("L4P_S02B03N460", ""))),
        RoomDevices("507", listOf(BedDevice("X1_S01B06N859", "1"), BedDevice("X1_S01B06N860", "2")), listOf(BedDevice("L4P_S02B03N465", ""))),
        RoomDevices("508", listOf(BedDevice("X1_S01B06N861", "1"), BedDevice("X1_S01B06N862", "2")), listOf(BedDevice("L4P_S02B03N483", ""))),
        RoomDevices("509", listOf(BedDevice("X1_S01B06N863", "1"), BedDevice("X1_S01B06N864", "2"), BedDevice("X1_S01B06N865", "3"), BedDevice("X1_S01B06N866", "5")), listOf(BedDevice("L4P_S02B03N531", ""))),
        RoomDevices("510", listOf(BedDevice("X1_S01B06N887", "1"), BedDevice("X1_S01B06N888", "2"), BedDevice("X1_S01B06N889", "3"), BedDevice("X1_S01B06N890", "5")), listOf(BedDevice("L4P_S02B03N478", ""))),
        RoomDevices("511", listOf(BedDevice("X1_S01B06N891", "1"), BedDevice("X1_S01B06N892", "2")), listOf(BedDevice("L4P_S02B03N508", ""))),
        RoomDevices("512", listOf(BedDevice("X1_S01B06N893", "1"), BedDevice("X1_S01B06N894", "2")), listOf(BedDevice("L4P_S02B03N461", ""))),
        RoomDevices("513", listOf(BedDevice("X1_S01B06N895", "1"), BedDevice("X1_S01B06N896", "2")), listOf(BedDevice("L4P_S02B03N454", ""))),
        RoomDevices("515", listOf(BedDevice("X1_S01B06N877", "1"), BedDevice("X1_S01B06N878", "2")), listOf(BedDevice("L4P_S02B03N527", ""))),
        RoomDevices("516", listOf(BedDevice("X1_S01B06N879", "1"), BedDevice("X1_S01B06N880", "2")), listOf(BedDevice("L4P_S02B03N462", ""))),
        RoomDevices("517", listOf(BedDevice("X1_S01B06N881", "1"), BedDevice("X1_S01B06N882", "2")), listOf(BedDevice("L4P_S02B03N486", ""))),
        RoomDevices("518", listOf(BedDevice("X1_S01B06N883", "1"), BedDevice("X1_S01B06N884", "2")), listOf(BedDevice("L4P_S02B03N471", ""))),
        RoomDevices("519", listOf(BedDevice("X1_S01B06N885", "1"), BedDevice("X1_S01B06N886", "2")), listOf(BedDevice("L4P_S02B03N484", ""))),
        RoomDevices("520", listOf(BedDevice("X1_S01B06N921", "1"), BedDevice("X1_S01B06N901", "2")), listOf(BedDevice("L4P_S02B03N468", ""))),
        RoomDevices("521", listOf(BedDevice("X1_S01B06N900", "1"), BedDevice("X1_S01B06N899", "2")), listOf(BedDevice("L4P_S02B03N491", ""))),
        RoomDevices("522", listOf(BedDevice("X1_S01B06N898", "1"), BedDevice("X1_S01B06N897", "2")), listOf(BedDevice("L4P_S02B03N512", ""))),
        RoomDevices("523", listOf(BedDevice("X1_S01B06N906", "1"), BedDevice("X1_S01B06N905", "2")), listOf(BedDevice("L4P_S02B03N467", ""))),
        RoomDevices("525", listOf(BedDevice("X1_S01B06N904", "1"), BedDevice("X1_S01B06N903", "2")), listOf(BedDevice("L4P_S02B03N489", ""))),
        RoomDevices("526", listOf(BedDevice("X1_S01B06N902", "1"), BedDevice("X1_S01B06N911", "2")), listOf(BedDevice("L4P_S02B03N516", ""))),
        RoomDevices("527", listOf(BedDevice("X1_S01B06N910", "1"), BedDevice("X1_S01B06N909", "2")), listOf(BedDevice("L4P_S02B03N496", ""))),
        RoomDevices("528", listOf(BedDevice("X1_S01B06N908", "1"), BedDevice("X1_S01B06N907", "2")), listOf(BedDevice("L4P_S02B03N542", ""))),
    )),
)

private val kDeviceIndex: Map<String, DeviceLocation> = buildMap {
    kFloorDevices.forEachIndexed { fi, floor ->
        floor.rooms.forEachIndexed { ri, room ->
            room.x1.forEach { d -> put(d.code, DeviceLocation(floor.name, room.room, HicarayKind.X1, fi, ri, d.bed)) }
            room.l4p.forEach { d -> put(d.code, DeviceLocation(floor.name, room.room, HicarayKind.L4P, fi, ri)) }
        }
    }
}

/** 用广播名反查位置（大小写、分隔符容错，允许固件加了前后缀）。 */
fun lookupDevice(bleName: String): DeviceLocation? {
    val name = bleName.trim()
    kDeviceIndex[name]?.let { return it }
    val norm = name.uppercase().replace('-', '_').replace(' ', '_')
    kDeviceIndex[norm]?.let { return it }
    return kDeviceIndex.entries.firstOrNull { norm.contains(it.key) || it.key.contains(norm) }?.value
}

/** 广播名形如 X1_S01B06N772 / L4P_S02B03N466；4G 机型（*LTE*）不走 WiFi 配网。 */
fun isHicarayDevice(name: String): Boolean {
    val compact = name.uppercase().replace("-", "_").replace(" ", "_").replace("_", "")
    if (compact.startsWith("X1LTE") || compact.startsWith("X2LTE") || compact.startsWith("L4PLTE")) return false
    return compact.startsWith("X1") || compact.startsWith("X2") || compact.startsWith("L4P")
}
