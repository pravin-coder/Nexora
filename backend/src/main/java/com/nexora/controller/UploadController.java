package com.nexora.controller;

import com.nexora.config.NexoraProperties;
import com.nexora.model.FileItemRecord;
import com.nexora.model.UploadSessionRecord;
import com.nexora.security.NexoraPrincipal;
import com.nexora.service.FileService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/uploads")
public class UploadController {
    private final FileService fileService;
    private final NexoraProperties properties;

    public record InitUploadRequest(
            @NotBlank String fileName,
            String mimeType,
            @Min(1) long totalSize,
            @Min(1) int totalChunks,
            String parentId
    ) {}

    public UploadController(FileService fileService, NexoraProperties properties) {
        this.fileService = fileService;
        this.properties = properties;
    }

    @PostMapping("/init")
    public ResponseEntity<UploadSessionRecord> init(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @Valid @RequestBody InitUploadRequest req
    ) {
        UploadSessionRecord session = fileService.initChunkedUpload(
                principal.userId(), req.fileName(), req.mimeType(),
                req.totalSize(), req.totalChunks(), req.parentId()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(session);
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<UploadSessionRecord> status(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String sessionId
    ) {
        return ResponseEntity.ok(fileService.getUploadSession(principal.userId(), sessionId));
    }

    @PutMapping("/{sessionId}/chunks/{index}")
    public ResponseEntity<Map<String, Object>> uploadChunk(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String sessionId,
            @PathVariable int index,
            HttpServletRequest request
    ) throws IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > properties.getUploadChunkSizeBytes()) {
            throw new com.nexora.exception.ApiException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "Chunk exceeds maximum allowed size of " + properties.getUploadChunkSizeBytes() + " bytes"
            );
        }
        Set<Integer> uploaded = fileService.saveChunk(
                principal.userId(), sessionId, index, request.getInputStream()
        );
        return ResponseEntity.ok(Map.of(
                "sessionId", sessionId,
                "chunkIndex", index,
                "uploadedCount", uploaded.size()
        ));
    }

    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<FileController.FileItemDto> complete(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String sessionId,
            HttpServletRequest request
    ) {
        FileItemRecord item = fileService.completeChunkedUpload(
                principal.userId(), principal.storageUuid(), principal.email(),
                sessionId, ClientIpResolver.resolve(request, properties.getTrustedProxyList())
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(FileController.FileItemDto.from(item));
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> cancel(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @PathVariable String sessionId
    ) {
        fileService.cancelUploadSession(principal.userId(), sessionId);
        return ResponseEntity.noContent().build();
    }
}
