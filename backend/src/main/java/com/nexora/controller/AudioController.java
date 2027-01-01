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
@RequestMapping("/api/v1/audio")
public class AudioController {
    private final FileService fileService;

    public AudioController(FileService fileService) {
        this.fileService = fileService;
    }

    @GetMapping
    public List<FileController.FileItemDto> listAudio(
            @AuthenticationPrincipal NexoraPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "60") int size
    ) {
        return fileService.listAudio(principal.userId(), page, size)
                .stream()
                .map(FileController.FileItemDto::from)
                .toList();
    }
}
