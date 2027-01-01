package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import com.nexora.model.FileItemRecord;
import com.nexora.model.UserRecord;
import com.nexora.repository.UserRepository;
import com.nexora.security.JwtService;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.FileService;
import com.nexora.service.StoragePathService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/v1/files")
public class FileController {
    private final FileService fileService;
    private final StoragePathService storagePathService;
    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final NexoraProperties properties;

    public record SignedUrlResponse(String url, String token, String purpose, long expiresIn) {}
    public record BatchSignedUrlItem(String id, String purpose) {}
    public record BatchSignedUrlRequest(List<BatchSignedUrlItem> items) {}
    public record BatchSignedUrlResult(String id, String purpose, String url, String token, long expiresIn) {}
    public record BatchSignedUrlResponse(List<BatchSignedUrlResult> items) {}

    public record FileItemDto(
            String id,
            String parentId,
            String name,
            boolean folder,
            String mimeType,
            long sizeBytes,
            boolean trashed,
            String thumbnailStatus,
            Instant takenAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        static FileItemDto from(FileItemRecord r) {
            return new FileItemDto(
                    r.id(), r.parentId(), r.name(), r.folder(), r.mimeType(),
                    r.sizeBytes(), r.trashed(), r.thumbnailStatus(), r.takenAt(),
                    r.createdAt(), r.updatedAt()
            );
        }
    }

    public record FilePageDto(
            List<FileItemDto> items,
            long totalCount,
            int offset,
            int limit,
            boolean hasMore
    ) {}

    public record CreateFolderRequest(@NotBlank String name, String parentId) {}
    public record FileNameLookupRequest(String parentId, List<String> names) {}
    public record UpdateItemRequest(String name, String parentId, Boolean moveToRoot) {}
    public record CopyItemRequest(String name, String parentId, Boolean copyToRoot) {}

    public FileController(
            FileService fileService,
            StoragePathService storagePathService,
            JwtService jwtService,
            UserRepository userRepository,
            NexoraProperties properties
    ) {
        this.fileService = fileService;
        this.storagePathService = storagePathService;
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.properties = properties;
    }

    @PostMapping("/{id}/signed-url")
    public SignedUrlResponse createSignedUrl(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            @RequestParam(defaultValue = "view") String purpose
    ) {
        String normalized = purpose.trim().toLowerCase();
        if (!"view".equals(normalized) && !"thumb".equals(normalized) && !"download".equals(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid purpose; expected view, thumb, or download");
        }
        FileItemRecord item = fileService.getOwnedItem(principal.userId(), id);
        if (item.folder()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot create media URL for a folder");
        }
        if (item.trashed()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File is in trash");
        }
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        String token = jwtService.generateMediaToken(principal.userId(), id, normalized, user.tokenVersion());
        String url = "/api/v1/media/" + id + "/" + normalized + "?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        return new SignedUrlResponse(url, token, normalized, JwtService.MEDIA_TOKEN_TTL_SECONDS);
    }

    @PostMapping("/signed-urls")
    public BatchSignedUrlResponse createSignedUrls(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestBody BatchSignedUrlRequest req
    ) {
        if (req == null || req.items() == null || req.items().isEmpty()) {
            return new BatchSignedUrlResponse(List.of());
        }
        if (req.items().size() > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot sign more than 120 items per request");
        }
        UserRecord user = userRepository.findById(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        List<BatchSignedUrlResult> results = new ArrayList<>(req.items().size());
        for (BatchSignedUrlItem entry : req.items()) {
            if (entry == null || entry.id() == null || entry.id().isBlank()) {
                continue;
            }
            String rawPurpose = entry.purpose() == null ? "view" : entry.purpose();
            String normalized = rawPurpose.trim().toLowerCase();
            if (!"view".equals(normalized) && !"thumb".equals(normalized) && !"download".equals(normalized)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid purpose; expected view, thumb, or download");
            }
            FileItemRecord item;
            try {
                item = fileService.getOwnedItem(principal.userId(), entry.id());
            } catch (ApiException ex) {
                if (ex.getStatus() == HttpStatus.NOT_FOUND) {
                    continue;
                }
                throw ex;
            }
            if (item.folder() || item.trashed()) {
                continue;
            }
            String token = jwtService.generateMediaToken(principal.userId(), item.id(), normalized, user.tokenVersion());
            String url = "/api/v1/media/" + item.id() + "/" + normalized + "?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
            results.add(new BatchSignedUrlResult(item.id(), normalized, url, token, JwtService.MEDIA_TOKEN_TTL_SECONDS));
        }
        return new BatchSignedUrlResponse(results);
    }

    @GetMapping
    public List<FileItemDto> list(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam(required = false) String parentId,
            @RequestParam(defaultValue = "false") boolean trashed,
            @RequestParam(required = false) String q
    ) {
        return fileService.list(principal.userId(), parentId, trashed, q)
                .stream()
                .map(FileItemDto::from)
                .toList();
    }

    @GetMapping("/page")
    public FilePageDto listPage(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam(required = false) String parentId,
            @RequestParam(defaultValue = "false") boolean trashed,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean foldersOnly,
            @RequestParam(defaultValue = "name") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset
    ) {
        String normalizedDirection = sortDir.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalizedDirection.equals("asc") && !normalizedDirection.equals("desc")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid sort direction");
        }
        FileService.FilePage page = fileService.listPage(
                principal.userId(),
                parentId,
                trashed,
                q,
                foldersOnly,
                sortBy,
                normalizedDirection.equals("desc"),
                limit,
                offset
        );
        List<FileItemDto> items = page.items().stream().map(FileItemDto::from).toList();
        boolean hasMore = (long) page.offset() + items.size() < page.totalCount();
        return new FilePageDto(items, page.totalCount(), page.offset(), page.limit(), hasMore);
    }

    @PostMapping("/lookup")
    public List<FileItemDto> lookupByNames(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestBody(required = false) FileNameLookupRequest req
    ) {
        if (req == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "File names are required");
        }
        return fileService.findChildrenByNames(principal.userId(), req.parentId(), req.names())
                .stream()
                .map(FileItemDto::from)
                .toList();
    }

    @PostMapping("/folders")
    public ResponseEntity<FileItemDto> createFolder(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @Valid @RequestBody CreateFolderRequest req,
            HttpServletRequest request
    ) {
        FileItemRecord folder = fileService.createFolder(
                principal.userId(), req.name(), req.parentId(),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList()), principal.email()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(FileItemDto.from(folder));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FileItemDto> upload(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String parentId,
            HttpServletRequest request
    ) {
        FileItemRecord saved = fileService.uploadMultipart(
                principal.userId(), principal.storageUuid(), principal.email(),
                file, parentId, ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(FileItemDto.from(saved));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean inline,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) throws IOException {
        FileItemRecord item = fileService.getOwnedItem(principal.userId(), id);
        if (item.trashed()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File is in trash");
        }
        return streamFile(item, principal.storageUuid(), inline, rangeHeader);
    }

    public ResponseEntity<StreamingResponseBody> streamFile(
            FileItemRecord item,
            String storageUuid,
            boolean inline,
            String rangeHeader
    ) throws IOException {
        if (item.trashed()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File is in trash");
        }
        if (item.folder() || item.storageRelPath() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Cannot download a folder");
        }
        Path path = storagePathService.resolveUserFile(storageUuid, item.storageRelPath());
        if (!Files.exists(path)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Stored file missing on disk");
        }

        long fileLength = Files.size(path);
        String storedMime = item.mimeType() != null ? item.mimeType() : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        boolean safeInline = FileService.isSafeForInline(storedMime, item.name());
        boolean serveInline = inline && safeInline;
        String responseContentType = safeInline ? storedMime : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        String encodedName = URLEncoder.encode(item.name(), StandardCharsets.UTF_8).replace("+", "%20");
        String disposition = (serveInline ? "inline" : "attachment") + "; filename*=UTF-8''" + encodedName;

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set(HttpHeaders.CONTENT_TYPE, responseContentType);
        headers.set(HttpHeaders.CONTENT_DISPOSITION, disposition);
        headers.set(HttpHeaders.CACHE_CONTROL, "private, max-age=300");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "sandbox; default-src 'none'; frame-ancestors 'none'");

        if (rangeHeader != null && !rangeHeader.isBlank()) {
            ByteRange range = parseSingleByteRange(rangeHeader, fileLength);
            if (range == null) {
                headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + fileLength);
                return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE).headers(headers).build();
            }

            long contentLength = range.end() - range.start() + 1;
            headers.setContentLength(contentLength);
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + range.start() + "-" + range.end() + "/" + fileLength);

            final long finalStart = range.start();
            final long finalLength = contentLength;
            StreamingResponseBody body = out -> {
                try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
                    raf.seek(finalStart);
                    byte[] buf = new byte[64 * 1024];
                    long remaining = finalLength;
                    while (remaining > 0) {
                        int toRead = (int) Math.min(buf.length, remaining);
                        int read = raf.read(buf, 0, toRead);
                        if (read == -1) break;
                        out.write(buf, 0, read);
                        remaining -= read;
                    }
                }
            };
            return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).headers(headers).body(body);
        }

        headers.setContentLength(fileLength);
        StreamingResponseBody body = out -> {
            try (InputStream in = Files.newInputStream(path)) {
                in.transferTo(out);
            }
        };
        return ResponseEntity.ok().headers(headers).body(body);
    }

    public ResponseEntity<StreamingResponseBody> streamThumbnail(FileItemRecord item, String storageUuid) throws IOException {
        if ("PENDING".equals(item.thumbnailStatus())) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).build();
        }
        if (item.thumbnailRelPath() == null) {
            return ResponseEntity.notFound().build();
        }
        Path path = storagePathService.resolveUserFile(storageUuid, item.thumbnailRelPath());
        if (!Files.exists(path)) {
            return ResponseEntity.notFound().build();
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_JPEG);
        headers.setContentLength(Files.size(path));
        headers.set(HttpHeaders.CACHE_CONTROL, "private, max-age=86400");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "sandbox; default-src 'none'; frame-ancestors 'none'");
        StreamingResponseBody body = out -> {
            try (InputStream in = Files.newInputStream(path)) {
                in.transferTo(out);
            }
        };
        return ResponseEntity.ok().headers(headers).body(body);
    }

    public record VerifiedMediaAccess(UserRecord user, FileItemRecord item) {}

    public VerifiedMediaAccess verifyMediaToken(String token, String fileId, String expectedPurpose) {
        if (token == null || token.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Missing media token");
        }
        Claims claims;
        try {
            claims = jwtService.parseAccessToken(token);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid or expired media token");
        }
        if (!JwtService.TOKEN_TYPE_MEDIA.equals(claims.get("typ", String.class))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Invalid token type");
        }
        if (!fileId.equals(claims.get("fid", String.class))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Token not valid for this file");
        }
        if (!expectedPurpose.equals(claims.get("pur", String.class))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Token not valid for this purpose");
        }
        String userId = claims.getSubject();
        Integer tokenVersion = claims.get(JwtService.CLAIM_TOKEN_VERSION, Integer.class);
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Account disabled");
        }
        if (tokenVersion == null || tokenVersion != user.tokenVersion()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Media token revoked");
        }
        FileItemRecord item = fileService.getOwnedItem(userId, fileId);
        if (item.folder() || item.trashed()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File not found");
        }
        return new VerifiedMediaAccess(user, item);
    }

    private record ByteRange(long start, long end) {}

    private static ByteRange parseSingleByteRange(String rangeHeader, long fileLength) {
        if (fileLength <= 0) {
            return null;
        }
        String trimmed = rangeHeader.trim();
        if (trimmed.length() <= 6 || !trimmed.regionMatches(true, 0, "bytes=", 0, 6)) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        // Reject empty, multi-range (comma), or malformed dash counts
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
            return null;
        }

        String startStr = spec.substring(0, dash).trim();
        String endStr = spec.substring(dash + 1).trim();
        if (startStr.isEmpty() && endStr.isEmpty()) {
            return null;
        }

        try {
            if (startStr.isEmpty()) {
                if (!isUnsignedDigits(endStr)) {
                    return null;
                }
                long suffix = Long.parseLong(endStr);
                if (suffix <= 0) {
                    return null;
                }
                long start = Math.max(0L, fileLength - suffix);
                return new ByteRange(start, fileLength - 1);
            }

            if (!isUnsignedDigits(startStr)) {
                return null;
            }
            long start = Long.parseLong(startStr);
            if (start < 0 || start >= fileLength) {
                return null;
            }

            if (endStr.isEmpty()) {
                return new ByteRange(start, fileLength - 1);
            }
            if (!isUnsignedDigits(endStr)) {
                return null;
            }
            long end = Long.parseLong(endStr);
            if (end < start) {
                return null;
            }
            return new ByteRange(start, Math.min(end, fileLength - 1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean isUnsignedDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    @GetMapping("/{id}/thumbnail")
    public ResponseEntity<StreamingResponseBody> thumbnail(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id
    ) throws IOException {
        FileItemRecord item = fileService.getOwnedItem(principal.userId(), id);
        if (item.trashed()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File is in trash");
        }
        return streamThumbnail(item, principal.storageUuid());
    }

    @PatchMapping("/{id}")
    public FileItemDto update(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            @RequestBody UpdateItemRequest req,
            HttpServletRequest request
    ) {
        FileItemRecord updated = fileService.updateItem(
                principal.userId(), principal.email(), id,
                req.name(), req.parentId(), Boolean.TRUE.equals(req.moveToRoot()),
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return FileItemDto.from(updated);
    }

    @PostMapping("/{id}/copy")
    public ResponseEntity<FileItemDto> copy(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            @RequestBody(required = false) CopyItemRequest req,
            HttpServletRequest request
    ) {
        String name = req != null ? req.name() : null;
        String parentId = req != null ? req.parentId() : null;
        boolean copyToRoot = req != null && Boolean.TRUE.equals(req.copyToRoot());
        FileItemRecord copied = fileService.copyItem(
                principal.userId(), principal.storageUuid(), principal.email(),
                id, parentId, copyToRoot, name,
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(FileItemDto.from(copied));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean permanent,
            HttpServletRequest request
    ) {
        fileService.deleteItem(
                principal.userId(), principal.storageUuid(), principal.email(),
                id, permanent, ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/restore")
    public FileItemDto restore(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String id,
            HttpServletRequest request
    ) {
        return FileItemDto.from(fileService.restoreItem(
                principal.userId(), principal.email(), id,
                ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        ));
    }
}
