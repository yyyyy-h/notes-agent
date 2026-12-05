package com.notesagent.api;

import com.notesagent.library.LibraryFiles;
import com.notesagent.library.LibraryFolders;
import com.notesagent.tenant.TenantContext;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/library")
public class LibraryController {
    private final LibraryFiles library;
    private final LibraryFolders folders;

    public LibraryController(LibraryFiles library, LibraryFolders folders) {
        this.library = library;
        this.folders = folders;
    }

    public record FolderDraft(String name, UUID parentId) {}
    public record FolderName(String name) {}
    public record MoveFile(UUID folderId) {}

    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "") String query,
                                    @RequestParam(defaultValue = "0") int offset,
                                    @RequestParam(required = false) UUID folderId,
                                    @RequestParam(defaultValue = "false") boolean unfiled) {
        if (offset < 0 || query.length() > 200 || (folderId != null && unfiled)) {
            throw new ApiException(400, "LIBRARY_QUERY", "查询超出范围");
        }
        List<LibraryFiles.File> files = library.list(TenantContext.require(), query.strip(), offset, folderId, unfiled);
        return Map.of("items", files.stream().limit(50).toList(), "hasMore", files.size() > 50);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public LibraryFiles.File upload(@RequestParam("file") MultipartFile file,
                                    @RequestParam(required = false) UUID folderId) throws java.io.IOException {
        if (file.getSize() > LibraryFiles.MAX_BYTES) throw new ApiException(413, "LIBRARY_FILE_SIZE", "文件不能超过 25 MB");
        return library.store(TenantContext.require(), file.getOriginalFilename(), file.getBytes(), folderId);
    }

    @GetMapping("/folders")
    public List<LibraryFolders.Folder> folders() {
        return folders.list(TenantContext.require());
    }

    @PostMapping("/folders")
    public LibraryFolders.Folder createFolder(@RequestBody FolderDraft body) {
        return folders.create(TenantContext.require(), body.parentId(), body.name());
    }

    @PatchMapping("/folders/{id}")
    public LibraryFolders.Folder renameFolder(@PathVariable UUID id, @RequestBody FolderName body) {
        return folders.rename(TenantContext.require(), id, body.name());
    }

    @DeleteMapping("/folders/{id}")
    public ResponseEntity<Void> deleteFolder(@PathVariable UUID id) {
        folders.deleteEmpty(TenantContext.require(), id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}/folder")
    public LibraryFiles.File move(@PathVariable UUID id, @RequestBody MoveFile body) {
        return library.move(TenantContext.require(), id, body.folderId()).orElseThrow(LibraryController::missing);
    }

    @GetMapping("/{id}")
    public LibraryFiles.File info(@PathVariable UUID id) {
        return library.info(TenantContext.require(), id).orElseThrow(LibraryController::missing);
    }

    @GetMapping("/{id}/pages")
    public List<LibraryFiles.Page> pages(@PathVariable UUID id, @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "1") int count) {
        info(id);
        if (page < 1 || count < 1 || count > 10) throw new ApiException(400, "LIBRARY_PAGE", "页码超出范围");
        return library.read(TenantContext.require(), id, page, count);
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        var content = library.content(TenantContext.require(), id, false).orElseThrow(LibraryController::missing);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.mime()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(content.name(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff").body(content.bytes());
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity<Void> retry(@PathVariable UUID id) {
        info(id);
        if (!library.retry(TenantContext.require(), id)) throw ApiException.conflict("LIBRARY_STATE", "只能重试解析失败的文件");
        return ResponseEntity.accepted().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (!library.delete(TenantContext.require(), id)) throw missing();
        return ResponseEntity.noContent().build();
    }

    private static ApiException missing() {
        return new ApiException(404, "LIBRARY_FILE_NOT_FOUND", "文件不存在");
    }
}
