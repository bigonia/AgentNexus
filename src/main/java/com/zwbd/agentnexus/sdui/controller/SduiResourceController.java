package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService.ResourceDetail;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService.ResourceView;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService.DuplicateResourceException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/sdui/resources")
@RequiredArgsConstructor
public class SduiResourceController {
    private final ResourceCatalogService resources;
    private final com.zwbd.agentnexus.sdui.resource.catalog.ResourceUploadService uploads;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ResourceDetail> create(@RequestParam String type, @RequestParam("file") MultipartFile file) {
        try { return ApiResponse.ok(uploads.create(type, file)); }
        catch (IllegalArgumentException error) { return ApiResponse.error(40000, error.getMessage()); }
        catch (DuplicateResourceException error) { return ApiResponse.error(40900, "resource already exists"); }
        catch (IOException error) { return ApiResponse.error(40000, "unable to read uploaded resource"); }
    }

    @GetMapping
    public ApiResponse<List<ResourceView>> list(@RequestParam(required = false) String valueType) {
        return ApiResponse.ok(resources.list(valueType));
    }

    @GetMapping("/{resourceId}")
    public ApiResponse<ResourceDetail> get(@PathVariable String resourceId) {
        return resources.find(resourceId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "resource not found"));
    }

    @GetMapping("/{resourceId}/preview")
    public ResponseEntity<byte[]> preview(@PathVariable String resourceId) {
        try {
            var preview = resources.preview(resourceId).orElse(null);
            if (preview == null) return ResponseEntity.notFound().build();
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(preview.mediaType()))
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .body(preview.bytes());
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @DeleteMapping("/{resourceId}")
    public ApiResponse<ResourceDeleteResponse> delete(@PathVariable String resourceId) {
        try {
            return resources.delete(resourceId) ? ApiResponse.ok(new ResourceDeleteResponse(true, false,
                    "Platform resource deleted; terminal files are unchanged"))
                    : ApiResponse.error(40400, "resource not found");
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    public record ResourceDeleteResponse(boolean deleted, boolean terminalFilesDeleted, String message) {}

}
