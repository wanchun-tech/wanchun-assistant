import { expect, test } from "nsh/test";
import { exportFileName, labels, parseCodes, prepareDraft, defaultDraft } from "./src/model";

test("编号规则与旧版一致：前缀 + 补零 + 后缀", () => {
  expect(
    labels({ prefix: "3A", start: "1", width: "2", suffix: "", skipFour: false }, 3, "房号"),
  ).toEqual(["3A01", "3A02", "3A03"]);
  expect(
    labels({ prefix: "", start: "1", width: "2", suffix: "床", skipFour: false }, 3, "床号"),
  ).toEqual(["01床", "02床", "03床"]);
});

test("跳过含 4 的序号后仍生成指定数量", () => {
  expect(
    labels({ prefix: "", start: "1", width: "2", suffix: "", skipFour: true }, 4, "房号"),
  ).toEqual(["01", "02", "03", "05"]);
});

test("清单解析：一行一台，两列取最后的编码", () => {
  expect(parseCodes("X1_S01B06N772\n201\tX1_S01B06N773，L4P_S02B03N466")).toEqual([
    "X1_S01B06N772",
    "X1_S01B06N773",
    "L4P_S02B03N466",
  ]);
});

test("创建表格校验与预览", () => {
  const draft = { ...defaultDraft(), name: "3A楼设备登记", roomCount: "2", bedCount: "2" };
  const preview = prepareDraft(draft);
  expect(preview.name).toBe("3A楼设备登记.xlsx");
  expect(preview.rooms).toEqual(["01", "02"]);
  expect(preview.beds).toEqual(["01床", "02床"]);
  expect(preview.rows).toBe(4);
  expect(() => prepareDraft({ ...draft, roomCount: "0" })).toThrow();
});

test("导出文件名去掉扩展名并剔非法字符", () => {
  expect(exportFileName({ name: "3A/楼.xlsx" } as never)).toBe("3A_楼-已填写.xlsx");
});
