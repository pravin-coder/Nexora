package com.nexora.controller;

import com.nexora.security.NexoraPrincipal;
import com.nexora.service.FileService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/photos")
public class PhotoController {
    private final FileService fileService;

    public PhotoController(FileService fileService) {
        this.fileService = fileService;
    }

    @GetMapping
    public List<FileController.FileItemDto> timeline(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "60") int size
    ) {
        return fileService.listPhotos(principal.userId(), page, size)
                .stream()
                .map(FileController.FileItemDto::from)
                .toList();
    }
}
