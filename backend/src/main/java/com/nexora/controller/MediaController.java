package com.nexora.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/media")
public class MediaController {
    private final FileController fileController;

    public MediaController(FileController fileController) {
        this.fileController = fileController;
    }

    @GetMapping("/{id}/view")
    public ResponseEntity<StreamingResponseBody> view(
            @PathVariable String id,
            @RequestParam String token,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) throws IOException {
        FileController.VerifiedMediaAccess access = fileController.verifyMediaToken(token, id, "view");
        return fileController.streamFile(access.item(), access.user().storageUuid(), true, rangeHeader);
    }

    @GetMapping("/{id}/thumb")
    public ResponseEntity<StreamingResponseBody> thumb(
            @PathVariable String id,
            @RequestParam String token
    ) throws IOException {
        FileController.VerifiedMediaAccess access = fileController.verifyMediaToken(token, id, "thumb");
        return fileController.streamThumbnail(access.item(), access.user().storageUuid());
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @PathVariable String id,
            @RequestParam String token,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) throws IOException {
        FileController.VerifiedMediaAccess access = fileController.verifyMediaToken(token, id, "download");
        return fileController.streamFile(access.item(), access.user().storageUuid(), false, rangeHeader);
    }
}
