import { useEffect, useState } from 'react';
import { fetchNoteImageBlob } from '../api/client';

/**
 * 富文本里的图片：仍然**带 Bearer 拉字节**再渲染。
 *
 * 为什么不直接 `<img src="/api/notes/images/x">`：
 * 图片接口要求 Authorization 头，而 `<img>` 带不了头。
 * 这里用 fetch + objectURL，token 就不会落到 URL / 日志里。
 */
export default function RichImage({ src, alt }: { src: string; alt?: string }) {
  const [blobUrl, setBlobUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let objectUrl: string | null = null;
    let cancelled = false;
    if (!src.startsWith('/api/')) {
      setBlobUrl(src);
      return () => undefined;
    }
    void (async () => {
      try {
        const url = await fetchNoteImageBlob(src);
        if (cancelled) {
          URL.revokeObjectURL(url);
          return;
        }
        objectUrl = url;
        setBlobUrl(url);
      } catch {
        if (!cancelled) {
          setFailed(true);
        }
      }
    })();
    return () => {
      cancelled = true;
      if (objectUrl !== null) {
        URL.revokeObjectURL(objectUrl);
      }
    };
  }, [src]);

  if (failed) {
    return <span className="muted">[图片加载失败]</span>;
  }
  if (blobUrl === null) {
    return <span className="muted">[图片加载中…]</span>;
  }
  return <img className="md-image" src={blobUrl} alt={alt ?? ''} draggable={false} />;
}
