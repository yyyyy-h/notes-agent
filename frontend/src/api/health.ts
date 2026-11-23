/** 后端健康检查的响应契约。字段与 `HealthController` 一一对应。 */
export type Health = {
  status: string;
  service: string;
  apiVersion: string;
};

/**
 * 探测后端。
 *
 * <p>走相对路径 `/api/health`：开发期由 Vite 代理转发，生产由反向代理转发。
 * 前端代码里不出现后端地址，换环境不用改代码。
 */
export async function fetchHealth(signal?: AbortSignal): Promise<Health> {
  const response = await fetch('/api/health', { signal });
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`);
  }
  return (await response.json()) as Health;
}
