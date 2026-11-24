//! 内置设备清单（岱岳颐养服务中心 2/3/3A/5 楼，共 266 台）。
//! 由 shared 的 DeviceCatalog.kt 生成，请勿手改。

pub struct BedDevice {
    pub code: &'static str,
    pub bed: &'static str,
}

pub struct Room {
    pub room: &'static str,
    pub x1: &'static [BedDevice],
    pub l4p: &'static [BedDevice],
}

pub struct Floor {
    pub name: &'static str,
    pub rooms: &'static [Room],
}

pub static FLOORS: &[Floor] = &[

    Floor { name: "2楼", rooms: &[
        Room { room: "201", x1: &[BedDevice { code: "X1_S01B06N818", bed: "1" }, BedDevice { code: "X1_S01B06N829", bed: "2" }, BedDevice { code: "X1_S01B06N833", bed: "3" }, BedDevice { code: "X1_S01B06N831", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N662", bed: "" }] },
        Room { room: "202", x1: &[BedDevice { code: "X1_S01B06N817", bed: "1" }, BedDevice { code: "X1_S01B06N823", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N663", bed: "" }] },
        Room { room: "203", x1: &[BedDevice { code: "X1_S01B06N841", bed: "1" }, BedDevice { code: "X1_S01B06N856", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N604", bed: "" }] },
        Room { room: "205", x1: &[BedDevice { code: "X1_S01B06N855", bed: "1" }, BedDevice { code: "X1_S01B06N838", bed: "2" }, BedDevice { code: "X1_S01B06N850", bed: "3" }, BedDevice { code: "X1_S01B06N827", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N628", bed: "" }] },
        Room { room: "206", x1: &[BedDevice { code: "X1_S01B06N852", bed: "1" }, BedDevice { code: "X1_S01B06N849", bed: "2" }, BedDevice { code: "X1_S01B06N853", bed: "3" }, BedDevice { code: "X1_S01B06N840", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N624", bed: "" }] },
        Room { room: "207", x1: &[BedDevice { code: "X1_S01B06N854", bed: "1" }, BedDevice { code: "X1_S01B06N843", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N608", bed: "" }] },
        Room { room: "208", x1: &[BedDevice { code: "X1_S01B06N842", bed: "1" }, BedDevice { code: "X1_S01B06N844", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N623", bed: "" }] },
        Room { room: "209", x1: &[BedDevice { code: "X1_S01B06N847", bed: "1" }, BedDevice { code: "X1_S01B06N848", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N492", bed: "" }] },
        Room { room: "210", x1: &[BedDevice { code: "X1_S01B06N851", bed: "1" }, BedDevice { code: "X1_S01B06N846", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N634", bed: "" }] },
        Room { room: "211", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N523", bed: "" }] },
        Room { room: "212", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N506", bed: "" }] },
        Room { room: "213", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N522", bed: "" }] },
        Room { room: "215", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N511", bed: "" }] },
        Room { room: "216", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N502", bed: "" }] },
        Room { room: "217", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N504", bed: "" }] },
        Room { room: "218", x1: &[], l4p: &[BedDevice { code: "L4P_S02B03N537", bed: "" }] },
    ] },
    Floor { name: "3楼", rooms: &[
        Room { room: "301", x1: &[BedDevice { code: "X1_S01B06N814", bed: "1" }, BedDevice { code: "X1_S01B06N815", bed: "2" }, BedDevice { code: "X1_S01B06N806", bed: "3" }, BedDevice { code: "X1_S01B06N802", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N518", bed: "" }] },
        Room { room: "302", x1: &[BedDevice { code: "X1_S01B06N805", bed: "1" }, BedDevice { code: "X1_S01B06N804", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N530", bed: "" }] },
        Room { room: "303", x1: &[BedDevice { code: "X1_S01B06N803", bed: "1" }, BedDevice { code: "X1_S01B06N794", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N532", bed: "" }] },
        Room { room: "305", x1: &[BedDevice { code: "X1_S01B06N785", bed: "1" }, BedDevice { code: "X1_S01B06N809", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N473", bed: "" }] },
        Room { room: "306", x1: &[BedDevice { code: "X1_S01B06N807", bed: "1" }, BedDevice { code: "X1_S01B06N795", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N503", bed: "" }] },
        Room { room: "307", x1: &[BedDevice { code: "X1_S01B06N796", bed: "1" }, BedDevice { code: "X1_S01B06N808", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N487", bed: "" }] },
        Room { room: "308", x1: &[BedDevice { code: "X1_S01B06N920", bed: "1" }, BedDevice { code: "X1_S01B06N813", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N533", bed: "" }] },
        Room { room: "309", x1: &[BedDevice { code: "X1_S01B06N784", bed: "1" }, BedDevice { code: "X1_S01B06N786", bed: "2" }, BedDevice { code: "X1_S01B06N918", bed: "3" }, BedDevice { code: "X1_S01B06N917", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N472", bed: "" }] },
        Room { room: "310", x1: &[BedDevice { code: "X1_S01B06N779", bed: "1" }, BedDevice { code: "X1_S01B06N797", bed: "2" }, BedDevice { code: "X1_S01B06N919", bed: "3" }, BedDevice { code: "X1_S01B06N830", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N541", bed: "" }] },
        Room { room: "311", x1: &[BedDevice { code: "X1_S01B06N791", bed: "1" }, BedDevice { code: "X1_S01B06N790", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N539", bed: "" }] },
        Room { room: "312", x1: &[BedDevice { code: "X1_S01B06N788", bed: "1" }, BedDevice { code: "X1_S01B06N816", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N476", bed: "" }] },
        Room { room: "313", x1: &[BedDevice { code: "X1_S01B06N800", bed: "1" }, BedDevice { code: "X1_S01B06N783", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N513", bed: "" }] },
        Room { room: "315", x1: &[BedDevice { code: "X1_S01B06N781", bed: "1" }, BedDevice { code: "X1_S01B06N777", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N524", bed: "" }] },
        Room { room: "316", x1: &[BedDevice { code: "X1_S01B06N801", bed: "1" }, BedDevice { code: "X1_S01B06N828", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N499", bed: "" }] },
        Room { room: "317", x1: &[BedDevice { code: "X1_S01B06N836", bed: "1" }, BedDevice { code: "X1_S01B06N789", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N505", bed: "" }] },
        Room { room: "318", x1: &[BedDevice { code: "X1_S01B06N780", bed: "1" }, BedDevice { code: "X1_S01B06N782", bed: "2" }, BedDevice { code: "X1_S01B06N787", bed: "3" }], l4p: &[BedDevice { code: "L4P_S02B03N475", bed: "" }] },
        Room { room: "319", x1: &[BedDevice { code: "X1_S01B06N798", bed: "1" }, BedDevice { code: "X1_S01B06N799", bed: "2" }, BedDevice { code: "X1_S01B06N832", bed: "3" }], l4p: &[] },
        Room { room: "320", x1: &[BedDevice { code: "X1_S01B06N812", bed: "1" }, BedDevice { code: "X1_S01B06N819", bed: "2" }, BedDevice { code: "X1_S01B06N834", bed: "3" }], l4p: &[] },
    ] },
    Floor { name: "3A楼", rooms: &[
        Room { room: "3A01", x1: &[BedDevice { code: "X1_S01B06N772", bed: "1" }, BedDevice { code: "X1_S01B06N773", bed: "2" }, BedDevice { code: "X1_S01B06N774", bed: "3" }, BedDevice { code: "X1_S01B06N775", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N466", bed: "" }] },
        Room { room: "3A02", x1: &[BedDevice { code: "X1_S01B06N776", bed: "1" }, BedDevice { code: "X1_S01B06N767", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N456", bed: "" }] },
        Room { room: "3A03", x1: &[BedDevice { code: "X1_S01B06N768", bed: "1" }, BedDevice { code: "X1_S01B06N769", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N510", bed: "" }] },
        Room { room: "3A05", x1: &[BedDevice { code: "X1_S01B06N770", bed: "1" }, BedDevice { code: "X1_S01B06N771", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N455", bed: "" }] },
        Room { room: "3A06", x1: &[BedDevice { code: "X1_S01B06N760", bed: "1" }, BedDevice { code: "X1_S01B06N761", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N529", bed: "" }] },
        Room { room: "3A07", x1: &[BedDevice { code: "X1_S01B06N759", bed: "1" }, BedDevice { code: "X1_S01B06N758", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N453", bed: "" }] },
        Room { room: "3A08", x1: &[BedDevice { code: "X1_S01B06N757", bed: "1" }, BedDevice { code: "X1_S01B06N766", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N494", bed: "" }] },
        Room { room: "3A09", x1: &[BedDevice { code: "X1_S01B06N765", bed: "1" }, BedDevice { code: "X1_S01B06N764", bed: "2" }, BedDevice { code: "X1_S01B06N763", bed: "3" }, BedDevice { code: "X1_S01B06N762", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N514", bed: "" }] },
        Room { room: "3A10", x1: &[BedDevice { code: "X1_S01B06N751", bed: "1" }, BedDevice { code: "X1_S01B06N750", bed: "2" }, BedDevice { code: "X1_S01B06N749", bed: "3" }, BedDevice { code: "X1_S01B06N748", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N536", bed: "" }] },
        Room { room: "3A11", x1: &[BedDevice { code: "X1_S01B06N747", bed: "1" }, BedDevice { code: "X1_S01B06N756", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N474", bed: "" }] },
        Room { room: "3A12", x1: &[BedDevice { code: "X1_S01B06N755", bed: "1" }, BedDevice { code: "X1_S01B06N754", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N495", bed: "" }] },
        Room { room: "3A13", x1: &[BedDevice { code: "X1_S01B06N752", bed: "1" }, BedDevice { code: "X1_S01B06N753", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N515", bed: "" }] },
        Room { room: "3A15", x1: &[BedDevice { code: "X1_S01B06N740", bed: "1" }, BedDevice { code: "X1_S01B06N741", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N493", bed: "" }] },
        Room { room: "3A16", x1: &[BedDevice { code: "X1_S01B06N738", bed: "1" }, BedDevice { code: "X1_S01B06N739", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N519", bed: "" }] },
        Room { room: "3A17", x1: &[BedDevice { code: "X1_S01B06N746", bed: "1" }, BedDevice { code: "X1_S01B06N737", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N534", bed: "" }] },
        Room { room: "3A18", x1: &[BedDevice { code: "X1_S01B06N744", bed: "1" }, BedDevice { code: "X1_S01B06N745", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N497", bed: "" }] },
        Room { room: "3A19", x1: &[BedDevice { code: "X1_S01B06N742", bed: "1" }, BedDevice { code: "X1_S01B06N743", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N520", bed: "" }] },
        Room { room: "3A20", x1: &[BedDevice { code: "X1_S01B06N913", bed: "1" }, BedDevice { code: "X1_S01B06N912", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N501", bed: "" }] },
        Room { room: "3A21", x1: &[BedDevice { code: "X1_S01B06N915", bed: "1" }, BedDevice { code: "X1_S01B06N914", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N498", bed: "" }] },
        Room { room: "3A22", x1: &[BedDevice { code: "X1_S01B06N916", bed: "1" }, BedDevice { code: "X1_S01B06N826", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N540", bed: "" }] },
        Room { room: "3A23", x1: &[BedDevice { code: "X1_S01B06N778", bed: "1" }, BedDevice { code: "X1_S01B06N820", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N500", bed: "" }] },
        Room { room: "3A25", x1: &[BedDevice { code: "X1_S01B06N835", bed: "1" }, BedDevice { code: "X1_S01B06N793", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N490", bed: "" }] },
        Room { room: "3A26", x1: &[BedDevice { code: "X1_S01B06N824", bed: "1" }, BedDevice { code: "X1_S01B06N825", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N521", bed: "" }] },
        Room { room: "3A27", x1: &[BedDevice { code: "X1_S01B06N811", bed: "1" }, BedDevice { code: "X1_S01B06N792", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N525", bed: "" }] },
        Room { room: "3A28", x1: &[BedDevice { code: "X1_S01B06N822", bed: "1" }, BedDevice { code: "X1_S01B06N821", bed: "2" }, BedDevice { code: "X1_S01B06N810", bed: "3" }], l4p: &[] },
        Room { room: "3A29", x1: &[BedDevice { code: "X1_S01B06N845", bed: "1" }, BedDevice { code: "X1_S01B06N839", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N610", bed: "" }] },
    ] },
    Floor { name: "5楼", rooms: &[
        Room { room: "501", x1: &[BedDevice { code: "X1_S01B06N872", bed: "1" }, BedDevice { code: "X1_S01B06N873", bed: "2" }, BedDevice { code: "X1_S01B06N874", bed: "3" }, BedDevice { code: "X1_S01B06N875", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N463", bed: "" }] },
        Room { room: "502", x1: &[BedDevice { code: "X1_S01B06N876", bed: "1" }, BedDevice { code: "X1_S01B06N867", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N528", bed: "" }] },
        Room { room: "503", x1: &[BedDevice { code: "X1_S01B06N868", bed: "1" }, BedDevice { code: "X1_S01B06N869", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N488", bed: "" }] },
        Room { room: "505", x1: &[BedDevice { code: "X1_S01B06N870", bed: "1" }, BedDevice { code: "X1_S01B06N871", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N509", bed: "" }] },
        Room { room: "506", x1: &[BedDevice { code: "X1_S01B06N857", bed: "1" }, BedDevice { code: "X1_S01B06N858", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N460", bed: "" }] },
        Room { room: "507", x1: &[BedDevice { code: "X1_S01B06N859", bed: "1" }, BedDevice { code: "X1_S01B06N860", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N465", bed: "" }] },
        Room { room: "508", x1: &[BedDevice { code: "X1_S01B06N861", bed: "1" }, BedDevice { code: "X1_S01B06N862", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N483", bed: "" }] },
        Room { room: "509", x1: &[BedDevice { code: "X1_S01B06N863", bed: "1" }, BedDevice { code: "X1_S01B06N864", bed: "2" }, BedDevice { code: "X1_S01B06N865", bed: "3" }, BedDevice { code: "X1_S01B06N866", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N531", bed: "" }] },
        Room { room: "510", x1: &[BedDevice { code: "X1_S01B06N887", bed: "1" }, BedDevice { code: "X1_S01B06N888", bed: "2" }, BedDevice { code: "X1_S01B06N889", bed: "3" }, BedDevice { code: "X1_S01B06N890", bed: "5" }], l4p: &[BedDevice { code: "L4P_S02B03N478", bed: "" }] },
        Room { room: "511", x1: &[BedDevice { code: "X1_S01B06N891", bed: "1" }, BedDevice { code: "X1_S01B06N892", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N508", bed: "" }] },
        Room { room: "512", x1: &[BedDevice { code: "X1_S01B06N893", bed: "1" }, BedDevice { code: "X1_S01B06N894", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N461", bed: "" }] },
        Room { room: "513", x1: &[BedDevice { code: "X1_S01B06N895", bed: "1" }, BedDevice { code: "X1_S01B06N896", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N454", bed: "" }] },
        Room { room: "515", x1: &[BedDevice { code: "X1_S01B06N877", bed: "1" }, BedDevice { code: "X1_S01B06N878", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N527", bed: "" }] },
        Room { room: "516", x1: &[BedDevice { code: "X1_S01B06N879", bed: "1" }, BedDevice { code: "X1_S01B06N880", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N462", bed: "" }] },
        Room { room: "517", x1: &[BedDevice { code: "X1_S01B06N881", bed: "1" }, BedDevice { code: "X1_S01B06N882", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N486", bed: "" }] },
        Room { room: "518", x1: &[BedDevice { code: "X1_S01B06N883", bed: "1" }, BedDevice { code: "X1_S01B06N884", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N471", bed: "" }] },
        Room { room: "519", x1: &[BedDevice { code: "X1_S01B06N885", bed: "1" }, BedDevice { code: "X1_S01B06N886", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N484", bed: "" }] },
        Room { room: "520", x1: &[BedDevice { code: "X1_S01B06N921", bed: "1" }, BedDevice { code: "X1_S01B06N901", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N468", bed: "" }] },
        Room { room: "521", x1: &[BedDevice { code: "X1_S01B06N900", bed: "1" }, BedDevice { code: "X1_S01B06N899", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N491", bed: "" }] },
        Room { room: "522", x1: &[BedDevice { code: "X1_S01B06N898", bed: "1" }, BedDevice { code: "X1_S01B06N897", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N512", bed: "" }] },
        Room { room: "523", x1: &[BedDevice { code: "X1_S01B06N906", bed: "1" }, BedDevice { code: "X1_S01B06N905", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N467", bed: "" }] },
        Room { room: "525", x1: &[BedDevice { code: "X1_S01B06N904", bed: "1" }, BedDevice { code: "X1_S01B06N903", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N489", bed: "" }] },
        Room { room: "526", x1: &[BedDevice { code: "X1_S01B06N902", bed: "1" }, BedDevice { code: "X1_S01B06N911", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N516", bed: "" }] },
        Room { room: "527", x1: &[BedDevice { code: "X1_S01B06N910", bed: "1" }, BedDevice { code: "X1_S01B06N909", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N496", bed: "" }] },
        Room { room: "528", x1: &[BedDevice { code: "X1_S01B06N908", bed: "1" }, BedDevice { code: "X1_S01B06N907", bed: "2" }], l4p: &[BedDevice { code: "L4P_S02B03N542", bed: "" }] },
    ] },
];

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    X1,
    L4P,
}

impl Kind {
    pub fn label(self) -> &'static str {
        match self {
            Kind::X1 => "生命体征 X1",
            Kind::L4P => "跌倒 L4P",
        }
    }

    pub fn short(self) -> &'static str {
        match self {
            Kind::X1 => "X1",
            Kind::L4P => "L4P",
        }
    }

    pub fn filter_label(self) -> &'static str {
        match self {
            Kind::X1 => "生命体征",
            Kind::L4P => "跌倒监测",
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Location {
    pub floor: &'static str,
    pub room: &'static str,
    pub kind: Kind,
    pub floor_index: usize,
    pub room_index: usize,
    pub bed: &'static str,
}

impl Location {
    pub fn spot_label(&self) -> String {
        if self.bed.is_empty() {
            self.room.to_owned()
        } else {
            format!("{} · {}床", self.room, self.bed)
        }
    }

    pub fn full_label(&self) -> String {
        format!("{} {} · {}", self.floor, self.spot_label(), self.kind.label())
    }

    pub fn short_label(&self) -> String {
        format!("{} · {}", self.spot_label(), self.kind.label())
    }

    pub fn task_label(&self) -> String {
        if self.bed.is_empty() {
            format!("{} · {}", self.room, self.kind.short())
        } else {
            format!("{}-{}床 · {}", self.room, self.bed, self.kind.short())
        }
    }

    pub fn sort_key(&self) -> String {
        format!(
            "{:02}{:03}{}{}",
            self.floor_index,
            self.room_index,
            if self.bed.is_empty() { "00".to_owned() } else { self.bed.to_owned() },
            self.kind as u8
        )
    }

    /// 设备类型过滤（页面上按生命体征 / 跌倒筛）。
    pub fn matches_kind(&self, kind: Option<Kind>) -> bool {
        kind.is_none_or(|wanted| wanted == self.kind)
    }
}

/// 按广播名反查位置（大小写、分隔符容错）。
pub fn lookup(name: &str) -> Option<Location> {
    let name = name.trim();
    let normalized = name.to_uppercase().replace(['-', ' '], "_");
    for (floor_index, floor) in FLOORS.iter().enumerate() {
        for (room_index, room) in floor.rooms.iter().enumerate() {
            for bed in room.x1 {
                if bed.code.eq_ignore_ascii_case(name) || bed.code.eq_ignore_ascii_case(&normalized) {
                    return Some(Location {
                        floor: floor.name,
                        room: room.room,
                        kind: Kind::X1,
                        floor_index,
                        room_index,
                        bed: bed.bed,
                    });
                }
            }
            for bed in room.l4p {
                if bed.code.eq_ignore_ascii_case(name) || bed.code.eq_ignore_ascii_case(&normalized) {
                    return Some(Location {
                        floor: floor.name,
                        room: room.room,
                        kind: Kind::L4P,
                        floor_index,
                        room_index,
                        bed: bed.bed,
                    });
                }
            }
        }
    }
    None
}

/// 广播名是否希卡立设备；4G 机型（*LTE*）不走 WiFi 配网。
pub fn is_hicaray(name: &str) -> bool {
    let compact = name.to_uppercase().replace(['-', '_', ' '], "");
    if compact.starts_with("X1LTE") || compact.starts_with("X2LTE") || compact.starts_with("L4PLTE") {
        return false;
    }
    compact.starts_with("X1") || compact.starts_with("X2") || compact.starts_with("L4P")
}

/// 清单里的全部编码（按楼层/房间/床位顺序）。
pub fn all_codes() -> Vec<&'static str> {
    let mut codes = Vec::new();
    for floor in FLOORS {
        for room in floor.rooms {
            for bed in room.x1 {
                codes.push(bed.code);
            }
            for bed in room.l4p {
                codes.push(bed.code);
            }
        }
    }
    codes
}
