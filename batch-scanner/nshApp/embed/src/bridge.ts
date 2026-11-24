import { host } from "nsh";

/**
 * 宿主（Kotlin）与 TSX 之间只传 JSON 文本：复杂结构统一 JSON.parse，
 * 出错时把宿主给的中文提示原样抛给页面。
 */
export async function call<T>(name: string, args?: unknown, timeout?: number): Promise<T> {
  const raw = await host.call(name, args ?? null, timeout === undefined ? undefined : { timeout });
  if (typeof raw !== "string") throw new Error("宿主返回格式异常");
  return JSON.parse(raw) as T;
}

/** 返回 true / 纯字符串这类简单值的方法。 */
export async function callRaw<T = unknown>(name: string, args?: unknown, timeout?: number): Promise<T> {
  return (await host.call(name, args ?? null, timeout === undefined ? undefined : { timeout })) as T;
}

/** 宿主主动推上来的事件，payload 是 { data: "<json>" }。 */
export function listen<T>(name: string, handler: (data: T) => void): () => void {
  return host.on(name, (payload) => {
    const text = (payload as { data?: unknown } | null)?.data;
    if (typeof text !== "string") return;
    try {
      handler(JSON.parse(text) as T);
    } catch {
      // 事件格式不对就当没收到，页面不因此报错。
    }
  });
}

export function available(): boolean {
  try {
    return host.available();
  } catch {
    return false;
  }
}
