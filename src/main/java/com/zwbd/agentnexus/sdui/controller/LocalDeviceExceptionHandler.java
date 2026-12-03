package com.zwbd.agentnexus.sdui.controller;
import com.zwbd.agentnexus.common.web.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
@RestControllerAdvice(assignableTypes = {LocalRecordingController.class, DeviceTimeController.class})
public class LocalDeviceExceptionHandler {
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Object>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(ApiResponse.error(40000, e.getMessage()));
    }
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Object>> conflict(IllegalStateException e) {
        return ResponseEntity.status(409).body(ApiResponse.error(40900, e.getMessage()));
    }
    @ExceptionHandler(java.util.concurrent.CompletionException.class)
    public ResponseEntity<ApiResponse<Object>> asynchronous(java.util.concurrent.CompletionException e) {
        Throwable cause=e;while(cause.getCause()!=null)cause=cause.getCause();
        if(cause instanceof IllegalArgumentException invalid)return invalid(invalid);
        if(cause instanceof IllegalStateException conflict)return conflict(conflict);
        return ResponseEntity.status(503).body(ApiResponse.error(50300,"device_operation_failed"));
    }
}
