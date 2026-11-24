package com.notesagent.api;

import com.notesagent.notes.NoteImageService;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 笔记图片：上传与读取。两者都要求登录（Bearer），受 RLS 保护。 */
@RestController
@RequestMapping("/api/notes/images")
public class NoteImageController {

    private final NoteImageService images;

    public NoteImageController(NoteImageService images) {
        this.images = images;
    }

    /** 上传一张图，返回可直接写进 markdown 的地址。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file)
            throws Exception {
        UUID id = images.store(file.getBytes(), file.getContentType());
        return Map.of(
                "id", id.toString(),
                "url", "/api/notes/images/" + id);
    }

    /** 读取图片字节。前端用 fetch + objectURL 渲染（不把 token 放进 URL）。 */
    @GetMapping("/{id}")
    public ResponseEntity<byte[]> get(@PathVariable UUID id) {
        NoteImageService.Stored image = images.load(id)
                .orElseThrow(() -> new ApiException(404, "IMAGE_NOT_FOUND", "图片不存在"));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.mime()))
                .header("Cache-Control", "private, max-age=86400")
                .body(image.bytes());
    }
}
