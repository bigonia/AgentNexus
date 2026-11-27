package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/sdui/custom-pages")
@RequiredArgsConstructor
public class CustomPageLibraryController {
    private final CustomPageLibraryService pages;

    @GetMapping
    public ApiResponse<List<CustomPageLibraryService.Page>> list() { return ApiResponse.ok(pages.list()); }

    @PutMapping("/{module}/{type}")
    public ApiResponse<CustomPageLibraryService.Page> update(@PathVariable String module, @PathVariable String type,
            @RequestBody CustomPageLibraryService.Presentation presentation) {
        return ApiResponse.ok(pages.update(module, type, presentation));
    }
}
