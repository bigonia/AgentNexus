package com.zwbd.agentnexus.sdui.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

@Slf4j
@RestControllerAdvice(assignableTypes = {AgentAccessController.class, AgentMcpController.class, TerminalSceneController.class})
public class AgentErrorAdvice {
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    public ResponseEntity<?> invalid(Exception e) {
        return ResponseEntity.badRequest().body(Map.of("ok",false,"error","invalid_value","reason","请求参数无效，请检查契约、类型及必填字段"));
    }
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<?> mediaType(Exception e) {
        return ResponseEntity.status(415).body(Map.of("ok",false,"error","invalid_value","reason","请求 Content-Type 不符合契约"));
    }
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<?> tooLarge(Exception e) {
        return ResponseEntity.status(413).body(Map.of("ok",false,"error","invalid_value","reason","上传资源超出允许大小"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> internal(Exception e) {
        log.error("Agent 接口内部异常",e);
        return ResponseEntity.internalServerError().body(Map.of("ok",false,"error","internal_error","reason","平台内部处理失败，请查看服务端日志"));
    }
}
