import { useEffect, useRef, useState } from 'react';
import { libraryFileUrl } from '../api/client';

const imageTypes = new Set(['jpg', 'jpeg', 'png', 'gif', 'webp']);

export default function ChatAttachment({ file, status, onOpen, onRemove }: {
  file: { id: string; name: string };
  status?: string;
  onOpen: () => void;
  onRemove?: () => void;
}) {
  const extension = file.name.split('.').at(-1)?.toLowerCase() ?? '';
  const isImage = imageTypes.has(extension);
  const tile = useRef<HTMLButtonElement>(null);
  const dialog = useRef<HTMLDialogElement>(null);
  const [url, setUrl] = useState<string>();
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    if (!isImage) return;
    let active = true;
    let objectUrl: string | undefined;
    const load = () => {
      void libraryFileUrl(file.id).then((source) => {
        if (!active) {
          URL.revokeObjectURL(source);
          return;
        }
        objectUrl = source;
        setUrl(source);
      }).catch(() => undefined);
    };
    const observer = typeof IntersectionObserver === 'undefined' ? undefined : new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) {
        observer?.disconnect();
        load();
      }
    }, { rootMargin: '120px' });
    if (observer && tile.current) observer.observe(tile.current);
    else load();
    return () => {
      active = false;
      observer?.disconnect();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [file.id, isImage]);

  useEffect(() => {
    if (expanded) dialog.current?.showModal?.();
  }, [expanded]);

  function closePreview() {
    dialog.current?.close?.();
    setExpanded(false);
    tile.current?.focus();
  }

  return (
    <div className={`chat-attachment ${isImage ? 'chat-attachment-photo' : ''}`}>
      <button ref={tile} type="button" className="chat-attachment-main"
              aria-label={url ? `查看图片 ${file.name}` : undefined} title={file.name}
              onClick={() => url ? setExpanded(true) : onOpen()}>
        {url ? <img src={url} alt={file.name} draggable={false} /> : (
          <span className="chat-attachment-format" aria-hidden="true">{extension.toUpperCase().slice(0, 4) || 'FILE'}</span>
        )}
        <span className="chat-attachment-info"><span>{file.name}</span>{status && <small>{status}</small>}</span>
      </button>
      {onRemove && (
        <button type="button" className="chat-attachment-remove" aria-label={`移除附件 ${file.name}`} onClick={onRemove}>×</button>
      )}
      {expanded && url && (
        <dialog ref={dialog} className="chat-image-preview" aria-label={`图片预览 ${file.name}`}
                onCancel={(event) => { event.preventDefault(); closePreview(); }}
                onClick={(event) => { if (event.target === event.currentTarget) closePreview(); }}>
          <div className="chat-image-preview-frame">
            <img src={url} alt={file.name} />
            <div className="chat-image-preview-bar">
              <span>{file.name}</span>
              <button type="button" className="ghost" onClick={closePreview}>关闭</button>
            </div>
          </div>
        </dialog>
      )}
    </div>
  );
}
