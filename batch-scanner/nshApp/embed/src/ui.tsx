import { colorScheme, host, keyboardFrame, signal, Text, View, windowSize } from "nsh";
import { Button, Dialog, Input } from "nsh/base";
import type { JSX, TextStyle, ViewStyle } from "nsh";

/** 浅色 / 深色两套配色，取自旧版 Material 3 主题。 */
export type Palette = {
  bg: string;
  card: string;
  text: string;
  sub: string;
  border: string;
  brand: string;
  brandDisabled: string;
  brandText: string;
  tintBg: string;
  tintText: string;
  error: string;
  warn: string;
  ok: string;
  chipBg: string;
  chipSelBg: string;
  chipSelText: string;
  cameraBg: string;
  cameraSub: string;
  rowOkBg: string;
  rowBadBg: string;
  rowWarnBg: string;
  messageOk: string;
  messageBad: string;
  overlay: string;
  inputBg: string;
};

const LIGHT: Palette = {
  bg: "#F3F6F2",
  card: "#FFFFFF",
  text: "#173A2D",
  sub: "#5B6F65",
  border: "#DCE6DF",
  brand: "#1F6249",
  brandDisabled: "#9DB8AA",
  brandText: "#FFFFFF",
  tintBg: "#E7F1EB",
  tintText: "#173A2D",
  error: "#A23A2C",
  warn: "#B06A1F",
  ok: "#1F6249",
  chipBg: "#EEF3EF",
  chipSelBg: "#D9EAE1",
  chipSelText: "#123A2A",
  cameraBg: "#0C120F",
  cameraSub: "#A5CBB8",
  rowOkBg: "#E5F3EA",
  rowBadBg: "#FBECE8",
  rowWarnBg: "#FBF2E6",
  messageOk: "#EAF3EE",
  messageBad: "#FBEDEA",
  overlay: "rgba(10,20,15,0.45)",
  inputBg: "#FFFFFF",
};

const DARK: Palette = {
  bg: "#101A15",
  card: "#19261F",
  text: "#E4EDE6",
  sub: "#9BB0A5",
  border: "#2C3D34",
  brand: "#80C9A7",
  brandDisabled: "#3A4C42",
  brandText: "#0E1A13",
  tintBg: "#1E3227",
  tintText: "#DCEDE2",
  error: "#F0927F",
  warn: "#E0A860",
  ok: "#80C9A7",
  chipBg: "#1F2C25",
  chipSelBg: "#2A4033",
  chipSelText: "#E4EDE6",
  cameraBg: "#0C120F",
  cameraSub: "#A5CBB8",
  rowOkBg: "#1B2C22",
  rowBadBg: "#2E1F1B",
  rowWarnBg: "#2C2519",
  messageOk: "#1B2C22",
  messageBad: "#2E1F1B",
  overlay: "rgba(0,0,0,0.6)",
  inputBg: "#1F2C25",
};

/** 系统主题：colorScheme() 本身是原生接入器，这里转成信号，组件读它才会重画。 */
const darkTheme = signal(false);

/**
 * 配色对象是代理：每次取属性（都在 JSX 的样式表达式里）才读主题信号，
 * 这样系统切换深浅色时样式会跟着重算，而不是停在首帧的颜色。
 */
const paletteProxy: Palette = new Proxy({} as Palette, {
  get(_target, key): unknown {
    const current = darkTheme() ? DARK : LIGHT;
    return (current as unknown as Record<string | symbol, unknown>)[key];
  },
});

export function usePalette(): Palette {
  return paletteProxy;
}

export function bindTheme() {
  // 系统主题由宿主在启动和 uiMode 变化时推上来（colorScheme() 不会触发重画）。
  host.on("theme", (payload) => {
    const dark = (payload as { dark?: boolean } | null)?.dark;
    if (typeof dark === "boolean") darkTheme.set(dark);
  });
  darkTheme.set(colorScheme() === "dark");
}

export function Card(props: { c: Palette; children?: JSX.Element; style?: ViewStyle }) {
  return (
    <View
      style={{
        backgroundColor: props.c.card,
        borderRadius: 14,
        borderWidth: 1,
        borderColor: props.c.border,
        padding: 14,
        gap: 10,
        ...(props.style ?? {}),
      }}
    >
      {props.children}
    </View>
  );
}

export function Row(props: { children?: JSX.Element; style?: ViewStyle }) {
  return <View style={{ flexDirection: "row", alignItems: "center", gap: 8, ...(props.style ?? {}) }}>{props.children}</View>;
}

export function Spacer() {
  return <View style={{ flex: 1 }} />;
}

export function Title(props: { c: Palette; children?: JSX.Element; style?: TextStyle }) {
  return <Text style={{ fontSize: 15, fontWeight: "bold", color: props.c.text, ...(props.style ?? {}) }}>{props.children}</Text>;
}

export function Body(props: { c: Palette; children?: JSX.Element; style?: TextStyle }) {
  return <Text style={{ fontSize: 13, color: props.c.text, ...(props.style ?? {}) }}>{props.children}</Text>;
}

export function Hint(props: { c: Palette; children?: JSX.Element; style?: TextStyle; lines?: number }) {
  return (
    <Text
      style={{
        fontSize: 12,
        color: props.c.sub,
        lineHeight: 17,
        ...(props.lines === undefined ? {} : { numberOfLines: props.lines }),
        ...(props.style ?? {}),
      }}
    >
      {props.children}
    </Text>
  );
}

/** 主按钮：旧版是 Green 底的实心按钮。 */
export function PrimaryButton(props: {
  c: Palette;
  label: string;
  onPress?: () => void;
  disabled?: boolean;
  busy?: boolean;
  style?: ViewStyle;
}) {
  // 注意：disabled / style 都直接在 JSX 里读 props，NSH 才会在状态变化时重新计算；
  // 在函数体里先算成常量会停在首帧（按钮该亮时不亮）。
  return (
    <Button
      onPress={props.onPress}
      disabled={props.disabled === true || props.busy === true}
      style={{
        backgroundColor: props.disabled === true || props.busy === true ? props.c.brandDisabled : props.c.brand,
        borderRadius: 10,
        height: 46,
        alignItems: "center",
        justifyContent: "center",
        paddingHorizontal: 16,
        opacity: props.disabled === true || props.busy === true ? 0.75 : 1,
        ...(props.style ?? {}),
      }}
    >
      <Text
        style={{
          fontSize: 14,
          fontWeight: "bold",
          color: props.disabled === true || props.busy === true ? props.c.sub : props.c.brandText,
        }}
      >
        {props.busy === true ? "处理中…" : props.label}
      </Text>
    </Button>
  );
}

export function OutlineButton(props: {
  c: Palette;
  label: string;
  onPress?: () => void;
  disabled?: boolean;
  style?: ViewStyle;
}) {
  return (
    <Button
      onPress={props.onPress}
      disabled={props.disabled === true}
      style={{
        borderWidth: 1,
        borderColor: props.c.border,
        backgroundColor: props.c.card,
        borderRadius: 10,
        height: 46,
        alignItems: "center",
        justifyContent: "center",
        paddingHorizontal: 14,
        opacity: props.disabled === true ? 0.55 : 1,
        ...(props.style ?? {}),
      }}
    >
      <Text style={{ fontSize: 14, fontWeight: "600", color: props.c.text }}>{props.label}</Text>
    </Button>
  );
}

/** 文字按钮（旧版 TextButton）。 */
export function TextButton(props: {
  c: Palette;
  label: string;
  onPress?: () => void;
  disabled?: boolean;
  color?: string;
  style?: ViewStyle;
}) {
  return (
    <Button
      onPress={props.onPress}
      disabled={props.disabled === true}
      hitSlop={6}
      style={{
        paddingHorizontal: 8,
        paddingVertical: 6,
        borderRadius: 8,
        opacity: props.disabled === true ? 0.45 : 1,
        ...(props.style ?? {}),
      }}
    >
      <Text style={{ fontSize: 13, fontWeight: "600", color: props.color ?? props.c.brand }}>{props.label}</Text>
    </Button>
  );
}

export function Chip(props: { c: Palette; label: string; selected: boolean; onPress: () => void; style?: ViewStyle }) {
  return (
    <Button
      onPress={props.onPress}
      style={{
        backgroundColor: props.selected ? props.c.chipSelBg : props.c.chipBg,
        borderWidth: 1,
        borderColor: props.selected ? props.c.brand : props.c.border,
        borderRadius: 999,
        paddingHorizontal: 12,
        paddingVertical: 7,
        ...(props.style ?? {}),
      }}
    >
      <Text style={{ fontSize: 12, fontWeight: "600", color: props.selected ? props.c.chipSelText : props.c.sub }}>
        {props.label}
      </Text>
    </Button>
  );
}

/** 开关：旧版 Material Switch 的样子，用自绘胶囊实现，避免系统控件观感不一致。 */
export function Toggle(props: { c: Palette; value: boolean; onChange: (value: boolean) => void; disabled?: boolean }) {
  return (
    <View
      onPress={() => {
        if (props.disabled !== true) props.onChange(!props.value);
      }}
      style={{
        width: 46,
        height: 26,
        borderRadius: 999,
        backgroundColor: props.value ? props.c.brand : props.c.border,
        flexDirection: "row",
        alignItems: "center",
        paddingLeft: 3,
        opacity: props.disabled === true ? 0.5 : 1,
      }}
    >
      <View
        style={{
          width: 20,
          height: 20,
          borderRadius: 999,
          backgroundColor: "#FFFFFF",
          marginLeft: props.value ? 20 : 0,
        }}
      />
    </View>
  );
}

/** 带标题的输入框，外观对齐旧版 OutlinedTextField。 */
export function Field(props: {
  c: Palette;
  label?: string;
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  masked?: boolean;
  keyboardType?: "default" | "number-pad" | "numeric" | "decimal-pad" | "email-address" | "phone-pad";
  multiline?: boolean;
  minHeight?: number;
  autoCapitalize?: "none" | "sentences" | "words" | "characters";
  trailing?: JSX.Element;
  style?: ViewStyle;
}) {
  return (
    <View style={{ gap: 6, ...(props.style ?? {}) }}>
      {props.label ? <Text style={{ fontSize: 12, color: props.c.sub, fontWeight: "600" }}>{props.label}</Text> : null}
      <Row style={{ gap: 6 }}>
        <Input
          value={props.value}
          onChange={(event) => props.onChange(event.value)}
          placeholder={props.placeholder}
          masked={props.masked === true}
          keyboardType={props.keyboardType ?? "default"}
          autoCapitalize={props.autoCapitalize ?? "sentences"}
          multiline={props.multiline === true}
          style={{
            flex: 1,
            height: props.multiline === true ? (props.minHeight ?? 110) : 46,
            paddingHorizontal: 12,
            paddingTop: props.multiline === true ? 10 : 0,
            paddingBottom: props.multiline === true ? 10 : 0,
            fontSize: 14,
            color: props.c.text,
            placeholderColor: props.c.sub,
            backgroundColor: props.c.inputBg,
            borderWidth: 1,
            borderColor: props.c.border,
            borderRadius: 10,
          }}
        />
        {props.trailing}
      </Row>
    </View>
  );
}

/** 页面顶栏：两行标题 + 右侧操作。 */
export function Header(props: {
  c: Palette;
  title: string;
  subtitle: string;
  actions?: JSX.Element;
  topInset: number;
}) {
  return (
    <View
      style={{
        paddingTop: props.topInset + 10,
        paddingBottom: 10,
        paddingHorizontal: 16,
        backgroundColor: props.c.bg,
        borderBottomWidth: 1,
        borderBottomColor: props.c.border,
        flexDirection: "row",
        alignItems: "center",
        gap: 8,
      }}
    >
      <View style={{ flex: 1, gap: 2 }}>
        <Text style={{ fontSize: 20, fontWeight: "bold", color: props.c.text }}>{props.title}</Text>
        <Text style={{ fontSize: 11, color: props.c.sub, numberOfLines: 1 }}>{props.subtitle}</Text>
      </View>
      {props.actions}
    </View>
  );
}

/** 页内提示条（旧版的 message 卡片）。 */
export function MessageBar(props: { c: Palette; text: string; error: boolean }) {
  if (props.text === "") return null;
  return (
    <View
      style={{
        backgroundColor: props.error ? props.c.messageBad : props.c.messageOk,
        borderRadius: 12,
        padding: 12,
      }}
    >
      <Text style={{ fontSize: 13, color: props.error ? props.c.error : props.c.ok }}>{props.text}</Text>
    </View>
  );
}

export function Divider(props: { c: Palette; style?: ViewStyle }) {
  return <View style={{ height: 1, backgroundColor: props.c.border, ...(props.style ?? {}) }} />;
}

/** 底部弹出的对话框外壳（NSH 的 Dialog 自带遮罩与返回键处理）。 */
export function DialogCard(props: { c: Palette; children?: JSX.Element; style?: ViewStyle }) {
  return (
    <View
      style={{
        backgroundColor: props.c.card,
        borderRadius: 18,
        padding: 16,
        gap: 10,
        ...(props.style ?? {}),
      }}
    >
      {props.children}
    </View>
  );
}

/**
 * 居中的弹出层：Dialog 自带遮罩、返回键和动画，这里只负责把它摆到屏幕中间、
 * 限制高度，内容再高就在内部滚动（旧版 AlertDialog 的样子）。
 */
export function Modal(props: {
  c: Palette;
  children?: JSX.Element;
  onClose: () => void;
  width?: number;
  tall?: boolean;
}) {
  const size = windowSize();
  const keyboard = keyboardFrame();
  // 键盘弹出时把可用高度让出来，底部按钮不会被键盘挡住。
  const usable = Math.max(260, size.height - (keyboard.height > 0 ? keyboard.height : 0));
  return (
    <Dialog
      open={true}
      onOpenChange={(event) => {
        if (!event.open) props.onClose();
      }}
      backdropStyle={{ backgroundColor: props.c.overlay }}
      style={{ width: "100%", height: "100%", alignItems: "center", justifyContent: "center", padding: 16 }}
    >
      <View
        style={{
          width: "100%",
          maxWidth: props.width ?? 520,
          height: props.tall === true ? usable * 0.92 : undefined,
          maxHeight: usable * 0.92,
          backgroundColor: props.c.card,
          borderRadius: 18,
          padding: 16,
          gap: 10,
        }}
      >
        {props.children}
      </View>
    </Dialog>
  );
}

export function StatusDot(props: { color: string; size?: number }) {
  const size = props.size ?? 10;
  return <View style={{ width: size, height: size, borderRadius: 999, backgroundColor: props.color }} />;
}
