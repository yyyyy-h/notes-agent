package com.notesagent.library;

import com.notesagent.api.ApiException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;

@Service
public class LibraryAccess {
    public static final String HEADER = "X-Library-Capability";
    private final LibraryFiles library;
    private final ConcurrentHashMap<String, Grant> grants = new ConcurrentHashMap<>();

    public LibraryAccess(LibraryFiles library) {
        this.library = library;
    }

    public final class Grant implements AutoCloseable {
        private final UUID owner;
        private final List<UUID> attachments;
        private final Set<UUID> readable = ConcurrentHashMap.newKeySet();
        private final AtomicInteger operations = new AtomicInteger(24);
        private final String token = UUID.randomUUID() + "." + UUID.randomUUID();

        private Grant(UUID owner, List<UUID> attachments) {
            this.owner = owner;
            this.attachments = attachments;
            readable.addAll(attachments);
        }

        public String token() { return token; }

        @Override
        public void close() { grants.remove(token); }
    }

    public Grant allow(UUID owner, List<UUID> attachments) {
        if (attachments.isEmpty() && !library.available(owner)) return null;
        var grant = new Grant(owner, attachments);
        grants.put(grant.token(), grant);
        return grant;
    }

    public List<LibraryFiles.File> attachments(String token) {
        Grant grant = require(token);
        return grant.attachments.stream().map(id -> library.info(grant.owner, id))
                .flatMap(Optional::stream).toList();
    }

    public List<LibraryFiles.Page> search(String token, String query) {
        Grant grant = require(token);
        List<LibraryFiles.Page> pages = library.search(grant.owner, query, 10);
        pages.forEach(page -> grant.readable.add(page.fileId()));
        return pages;
    }

    public List<LibraryFiles.Page> read(String token, UUID file, int page, int count) {
        Grant grant = readable(token, file);
        return library.read(grant.owner, file, page, count);
    }

    public List<LibraryFiles.DocumentPage> document(String token, UUID file, int page) {
        Grant grant = readable(token, file);
        return library.document(grant.owner, file, page);
    }

    public LibraryFiles.Content renderSource(String token, UUID file) {
        Grant grant = readable(token, file);
        return library.content(grant.owner, file, true)
                .filter(content -> content.mime().equals("application/pdf") || content.mime().startsWith("image/"))
                .orElseThrow(() -> new ApiException(404, "LIBRARY_PAGE_NOT_FOUND", "没有可查看的图像"));
    }

    private Grant readable(String token, UUID file) {
        Grant grant = require(token);
        if (!grant.readable.contains(file)) throw ApiException.unauthorized("此文件尚未作为附件或检索结果提供");
        return grant;
    }

    private Grant require(String token) {
        Grant grant = grants.get(token);
        if (grant == null || grant.operations.getAndDecrement() <= 0) {
            throw ApiException.unauthorized("资料访问权限已结束");
        }
        return grant;
    }
}
